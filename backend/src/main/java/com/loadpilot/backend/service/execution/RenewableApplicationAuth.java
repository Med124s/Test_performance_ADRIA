package com.loadpilot.backend.service.execution;

import com.loadpilot.backend.enums.ApplicationAuthType;
import com.loadpilot.backend.service.auth.ApplicationAuthSpec;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Authentification partagee par les utilisateurs virtuels d'une execution ; en "Connexion automatique" et en OAuth2
 * Client Credentials, le jeton est renouvele apres un 401, et avant son expiration quand sa duree de vie est connue.
 */
public final class RenewableApplicationAuth {

    private static final Logger log = LoggerFactory.getLogger(RenewableApplicationAuth.class);

    /** Pause minimale entre deux reconnexions apres un echec. */
    static final long RETRY_COOLDOWN_NANOS = TimeUnit.SECONDS.toNanos(5);
    /** Renouvellement anticipe : au plus tard 30 s avant l'expiration annoncee... */
    static final Duration EARLY_RENEWAL_MAX_MARGIN = Duration.ofSeconds(30);
    /** ... et pas avant 90 % de la duree de vie (jetons courts). */
    static final int EARLY_RENEWAL_MARGIN_PERCENT = 10;
    private static final long NEVER = Long.MAX_VALUE;

    /**
     * Jeton en vigueur, son numero de generation (0 = jeton obtenu au debut de l'Execution) et l'instant (nanoTime) a
     * partir duquel il est renouvele avant expiration (Long.MAX_VALUE : duree de vie inconnue).
     */
    public record Current(ResolvedAuth resolved, long generation, long renewAtNanos) {

        public Current(ResolvedAuth resolved, long generation) {
            this(resolved, generation, NEVER);
        }
    }

    /**
     * Demandes de jeton de l'execution, hors resultats : demandes envoyees (la premiere comprise), echouees,
     * renouvellements reussis avant expiration, et apres un 401.
     */
    public record Counters(long requests, long failures, long earlyRenewals, long renewals) {
    }

    private final ApplicationAuthSpec spec;
    private final String applicationBaseUrl;
    private final long timeoutSeconds;
    private final ApplicationAuthenticator authenticator;
    private final RequestDetailRecorder recorder;
    private final LongSupplier nanoClock;
    private final com.loadpilot.backend.service.http.NetworkProfile network;
    private final ReentrantLock lock = new ReentrantLock();

    private volatile Current current;
    private long failedGeneration = -1;
    private long failedAtNanos;
    private int renewals;
    private int earlyRenewals;
    /** Demandes envoyees pendant le test (renouvellements, reussis ou non) et echecs. */
    private int requests;
    private int failures;
    /** Compteurs par seconde de l'execution (mesures V2) ; null avant leur demarrage. */
    private volatile LiveStats live;
    /** Execution annulee (mesures V2). */
    private volatile BooleanSupplier cancelled = () -> false;

    public RenewableApplicationAuth(ApplicationAuthSpec spec, ResolvedAuth initial, String applicationBaseUrl, long timeoutSeconds,
                                    ApplicationAuthenticator authenticator, RequestDetailRecorder recorder) {
        this(spec, initial, applicationBaseUrl, timeoutSeconds, authenticator, recorder,
                com.loadpilot.backend.service.http.NetworkProfile.inherit());
    }

    /** "network" : reglages reseau pour joindre l'application. */
    public RenewableApplicationAuth(ApplicationAuthSpec spec, ResolvedAuth initial, String applicationBaseUrl, long timeoutSeconds,
                                    ApplicationAuthenticator authenticator, RequestDetailRecorder recorder,
                                    com.loadpilot.backend.service.http.NetworkProfile network) {
        this(spec, initial, applicationBaseUrl, timeoutSeconds, authenticator, recorder, System::nanoTime, network);
    }

    RenewableApplicationAuth(ApplicationAuthSpec spec, ResolvedAuth initial, String applicationBaseUrl, long timeoutSeconds,
                             ApplicationAuthenticator authenticator, RequestDetailRecorder recorder, LongSupplier nanoClock) {
        this(spec, initial, applicationBaseUrl, timeoutSeconds, authenticator, recorder, nanoClock,
                com.loadpilot.backend.service.http.NetworkProfile.inherit());
    }

    RenewableApplicationAuth(ApplicationAuthSpec spec, ResolvedAuth initial, String applicationBaseUrl, long timeoutSeconds,
                             ApplicationAuthenticator authenticator, RequestDetailRecorder recorder, LongSupplier nanoClock,
                             com.loadpilot.backend.service.http.NetworkProfile network) {
        this.spec = spec;
        this.applicationBaseUrl = applicationBaseUrl;
        this.timeoutSeconds = timeoutSeconds;
        this.authenticator = authenticator;
        this.recorder = recorder;
        this.nanoClock = nanoClock;
        this.network = network == null ? com.loadpilot.backend.service.http.NetworkProfile.inherit() : network;
        this.current = new Current(initial, 0, renewAt(initial));
    }

    /**
     * Demandes de jeton lancees a partir de maintenant comptees aussi par seconde dans "stats" (requetes annexes, D15) ;
     * une demande coupee par l'annulation ("cancelled") sans reponse n'y est ni terminee ni en echec.
     */
    void measureIn(LiveStats stats, BooleanSupplier cancelled) {
        this.cancelled = cancelled;
        this.live = stats;
    }

    /** Demande d'un nouveau jeton, comptee par seconde (lancement, resultat et temps) si les mesures sont branchees. */
    private ResolvedAuth requestToken() throws ApplicationAuthenticationException {
        LiveStats stats = live;
        if (stats == null) return authenticator.authenticate(spec, applicationBaseUrl, timeoutSeconds, network);
        stats.auxiliaryLaunched(AuxiliaryKind.APPLICATION_TOKEN);
        long launchedAt = System.nanoTime();
        boolean ok = false;
        boolean noResponse = false;
        try {
            ResolvedAuth fresh = authenticator.authenticate(spec, applicationBaseUrl, timeoutSeconds, network);
            ok = true;
            return fresh;
        } catch (ApplicationAuthenticationException e) {
            // Injoignable : aucune reponse (erreur reseau, interruption, URL invalide).
            noResponse = e.kind() == ApplicationAuthenticationException.Kind.UNREACHABLE;
            throw e;
        } finally {
            // Coupee par l'annulation, sans reponse : ni terminee ni en echec, comme une requete metier (VirtualUserLoop).
            if (!(noResponse && cancelled.getAsBoolean())) {
                stats.auxiliaryCompleted(AuxiliaryKind.APPLICATION_TOKEN, ok, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - launchedAt));
            }
        }
    }

    /** Seuls la « Connexion automatique » et OAuth2 Client Credentials obtiennent un jeton, donc renouvelable. */
    public boolean renewable() {
        return renewable(spec);
    }

    /** Authentification qui obtient un jeton au lancement (compte dans les demandes de jeton). */
    public static boolean renewable(ApplicationAuthSpec spec) {
        return spec != null && (spec.type() == ApplicationAuthType.LOGIN_TOKEN
                || spec.type() == ApplicationAuthType.OAUTH2_CLIENT_CREDENTIALS);
    }

    /**
     * Jeton a utiliser ; renouvele d'abord s'il arrive a expiration, par un seul utilisateur virtuel a la fois : les autres
     * gardent le jeton en vigueur, encore valide. Apres un echec, nouvel essai au plus tot 5 s plus tard.
     */
    public Current current() {
        Current now = current;
        if (now.renewAtNanos() == NEVER || nanoClock.getAsLong() < now.renewAtNanos() || !renewable() || !lock.tryLock()) {
            return now;
        }
        try {
            Current latest = current;
            if (latest != now || nanoClock.getAsLong() < latest.renewAtNanos()) return latest;
            requests++;
            try {
                ResolvedAuth fresh = requestToken();
                Current next = new Current(fresh, latest.generation() + 1, renewAt(fresh));
                current = next;
                earlyRenewals++;
                maskInRequestDetails(fresh);
                log.info("Jeton de l'application renouvele avant expiration (renouvellement anticipe n° {}).", earlyRenewals);
                return next;
            } catch (ApplicationAuthenticationException e) {
                failures++;
                // Jeton conserve jusqu'a son expiration ; un 401 le fera renouveler ensuite.
                current = new Current(latest.resolved(), latest.generation(), nanoClock.getAsLong() + RETRY_COOLDOWN_NANOS);
                log.warn("Renouvellement du jeton avant expiration impossible : {}", e.getMessage());
                return current;
            }
        } finally {
            lock.unlock();
        }
    }

    /** Nombre de renouvellements reussis apres un 401 depuis le debut de l'Execution. */
    public int renewals() {
        lock.lock();
        try {
            return renewals;
        } finally {
            lock.unlock();
        }
    }

    /** Demandes de jeton de l'execution (la premiere, reussie, comprise) ; null si l'authentification n'obtient pas de jeton. */
    public Counters counters() {
        if (!renewable()) return null;
        lock.lock();
        try {
            return new Counters(1L + requests, failures, earlyRenewals, renewals);
        } finally {
            lock.unlock();
        }
    }

    /** Compteurs d'une premiere demande de jeton refusee (execution « Echouee ») ; null sans jeton a obtenir. */
    public static Counters failedFirstRequest(ApplicationAuthSpec spec) {
        return renewable(spec) ? new Counters(1, 1, 0, 0) : null;
    }

    /** Jeton a utiliser apres un 401 obtenu avec {@code used} : celui deja renouvele par un autre utilisateur virtuel, sinon un nouveau ; null si la reconnexion echoue. */
    public Current renewAfter(Current used) {
        if (!renewable()) return null;
        lock.lock();
        try {
            Current now = current;
            if (now.generation() != used.generation()) {
                return now;
            }
            if (failedGeneration == used.generation() && nanoClock.getAsLong() - failedAtNanos < RETRY_COOLDOWN_NANOS) {
                return null;
            }
            requests++;
            try {
                ResolvedAuth fresh = requestToken();
                Current next = new Current(fresh, now.generation() + 1, renewAt(fresh));
                current = next;
                renewals++;
                maskInRequestDetails(fresh);
                log.info("Jeton de l'application renouvele apres un 401 (renouvellement n° {}).", renewals);
                return next;
            } catch (ApplicationAuthenticationException e) {
                failures++;
                failedGeneration = used.generation();
                failedAtNanos = nanoClock.getAsLong();
                log.warn("Reconnexion a l'application impossible apres un 401 : {}", e.getMessage());
                return null;
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Instant du renouvellement anticipe d'un jeton obtenu maintenant : expiration moins 10 % de sa duree de vie, au plus
     * 30 s ; jamais si sa duree de vie est inconnue.
     */
    private long renewAt(ResolvedAuth resolved) {
        Duration lifetime = resolved == null ? null : resolved.lifetime();
        if (lifetime == null || lifetime.isZero() || lifetime.isNegative()) return NEVER;
        long lifetimeNanos = lifetime.toNanos();
        long margin = Math.min(EARLY_RENEWAL_MAX_MARGIN.toNanos(), lifetimeNanos * EARLY_RENEWAL_MARGIN_PERCENT / 100);
        return nanoClock.getAsLong() + lifetimeNanos - margin;
    }

    /** Masque le nouveau jeton dans le detail des requetes. */
    private void maskInRequestDetails(ResolvedAuth fresh) {
        if (recorder == null || !recorder.enabled()) return;
        Set<String> secrets = new LinkedHashSet<>(recorder.baseSecrets());
        secrets.addAll(StepTestRunner.resolvedSecrets(fresh));
        recorder.baseSecrets(secrets);
    }
}

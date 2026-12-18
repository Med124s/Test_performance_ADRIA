package com.loadpilot.backend.service.execution;

import com.loadpilot.backend.service.http.NetworkErrors;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.LongSupplier;

/**
 * Compteurs en memoire d'une execution en cours, pour le suivi en direct, le frein automatique et le mode stress.
 * Les mesures V2 (Measures : nouvelles operations, rejeux, en cours, natures d'echec et indices de reception, P99, requetes annexes,
 * retard des departs) sont tenues dans un anneau a part et ne servent a aucune decision de la V1.
 */
public final class LiveStats {

    /** Fenetre glissante du debit en temps reel (secondes). */
    private static final int WINDOW_SECONDS = 5;
    /** Plus longue fenetre glissante disponible (secondes). */
    public static final int MAX_WINDOW_SECONDS = 300;
    private static final int SLOTS = MAX_WINDOW_SECONDS + 1;

    private final LongSupplier nanoClock;
    private final long startedNanos;

    /** System.nanoTime() du demarrage des compteurs. */
    public long startedNanos() {
        return startedNanos;
    }

    private final AtomicInteger activeVirtualUsers = new AtomicInteger();
    private final AtomicInteger startedVirtualUsers = new AtomicInteger();
    private final LongAdder completedIterations = new LongAdder();
    private final LongAdder requests = new LongAdder();
    private final LongAdder successes = new LongAdder();
    private final LongAdder failures = new LongAdder();
    private final LongAdder responseTimeTotal = new LongAdder();
    private final List<StepCounters> steps = new ArrayList<>();
    // Compteurs par seconde (anneau), proteges par bucketSecond.
    private final long[] bucketSecond = new long[SLOTS];
    private final long[] bucketCount = new long[SLOTS];
    private final long[] bucketFailures = new long[SLOTS];
    private final long[] bucketThrottled = new long[SLOTS];
    /** Reponses HTTP recues (tous codes) et somme de leurs temps. */
    private final long[] bucketResponses = new long[SLOTS];
    private final long[] bucketResponseTime = new long[SLOTS];
    /** Histogramme des temps des reponses recues, alloue a la premiere reponse. */
    private final int[][] bucketLatency = new int[SLOTS][];
    private final long[] bucketTimeouts = new long[SLOTS];
    private final long[] bucketRefused = new long[SLOTS];
    private final long[] bucketTooManyRequests = new long[SLOTS];
    private final long[] bucketUnavailable = new long[SLOTS];
    // Niveau de charge par seconde (anneau, mode stress), protege par bucketSecond ; -1 = jamais note.
    private final long[] loadSecond = new long[SLOTS];
    private final int[] loadVirtualUsers = new int[SLOTS];
    private final double[] loadOfferedRps = new double[SLOTS];
    // Mesures V2 par seconde (anneau a part, alloue a la demande), protegees par bucketSecond.
    private final SecondMeasures[] measures = new SecondMeasures[SLOTS];
    /** Requetes metier lancees (nouvelles operations et rejeux apres un 429) et pas encore terminees. */
    private final AtomicLong inFlight = new AtomicLong();

    private static final class StepCounters {
        final StepExecutionSpec spec;
        final LongAdder requests = new LongAdder();
        final LongAdder successes = new LongAdder();
        final LongAdder failures = new LongAdder();
        final LongAdder responseTimeTotal = new LongAdder();

        StepCounters(StepExecutionSpec spec) {
            this.spec = spec;
        }
    }

    public record StepSnapshot(String stepId, String name, String method, long requests, long successes, long failures,
            Long avgResponseTimeMs) {
    }

    public record Snapshot(long elapsedMs, int activeVirtualUsers, int startedVirtualUsers, long completedIterations,
            long requests, long successes, long failures, double throughputRps, Long avgResponseTimeMs,
            List<StepSnapshot> steps) {
    }

    public LiveStats(List<StepExecutionSpec> stepSpecs) {
        this(stepSpecs, System::nanoTime);
    }

    /** "nanoClock" : horloge des fenetres par seconde (tests). */
    LiveStats(List<StepExecutionSpec> stepSpecs, LongSupplier nanoClock) {
        this.nanoClock = nanoClock;
        this.startedNanos = nanoClock.getAsLong();
        Arrays.fill(loadSecond, -1);
        stepSpecs.forEach(s -> steps.add(new StepCounters(s)));
    }

    public void virtualUserStarted() {
        startedVirtualUsers.incrementAndGet();
        activeVirtualUsers.incrementAndGet();
        long second = elapsedSeconds();
        synchronized (bucketSecond) {
            measuresFor(second).virtualUsersStarted++;
        }
    }

    public void virtualUserFinished() {
        activeVirtualUsers.decrementAndGet();
    }

    public void iterationCompleted() {
        completedIterations.increment();
    }

    /** Requetes enregistrees depuis le debut. */
    public long totalRequests() {
        return requests.sum();
    }

    /** Secondes entieres ecoulees depuis le demarrage des compteurs (seconde en cours). */
    public long elapsedSeconds() {
        return TimeUnit.NANOSECONDS.toSeconds(nanoClock.getAsLong() - startedNanos);
    }

    /** stepIndex : position (0..n-1) de l'etape dans le scenario. */
    public void record(int stepIndex, StepOutcome outcome) {
        record(stepIndex, outcome, false);
    }

    /** "throttled" : 429 respecte, compte comme un echec mais hors de la fenetre du frein automatique. */
    public void record(int stepIndex, StepOutcome outcome, boolean throttled) {
        requests.increment();
        (outcome.success() ? successes : failures).increment();
        responseTimeTotal.add(outcome.responseTimeMs());
        if (stepIndex >= 0 && stepIndex < steps.size()) {
            StepCounters step = steps.get(stepIndex);
            step.requests.increment();
            (outcome.success() ? step.successes : step.failures).increment();
            step.responseTimeTotal.add(outcome.responseTimeMs());
        }
        Integer status = outcome.httpStatus();
        long second = elapsedSeconds();
        synchronized (bucketSecond) {
            int slot = (int) (second % SLOTS);
            if (bucketSecond[slot] != second) {
                bucketSecond[slot] = second;
                bucketCount[slot] = 0;
                bucketFailures[slot] = 0;
                bucketThrottled[slot] = 0;
                bucketResponses[slot] = 0;
                bucketResponseTime[slot] = 0;
                if (bucketLatency[slot] != null) Arrays.fill(bucketLatency[slot], 0);
                bucketTimeouts[slot] = 0;
                bucketRefused[slot] = 0;
                bucketTooManyRequests[slot] = 0;
                bucketUnavailable[slot] = 0;
            }
            bucketCount[slot]++;
            if (throttled) {
                bucketThrottled[slot]++;
            } else if (!outcome.success()) {
                bucketFailures[slot]++;
            }
            if (status != null) {
                bucketResponses[slot]++;
                bucketResponseTime[slot] += outcome.responseTimeMs();
                if (bucketLatency[slot] == null) bucketLatency[slot] = new int[LatencyHistogram.BUCKETS];
                bucketLatency[slot][LatencyHistogram.bucketOf(outcome.responseTimeMs())]++;
                if (status == ThrottlePolicy.TOO_MANY_REQUESTS) bucketTooManyRequests[slot]++;
                if (status == 502 || status == 503 || status == 504) bucketUnavailable[slot]++;
            } else if (NetworkErrors.TIMEOUT.equals(outcome.networkError())) {
                bucketTimeouts[slot]++;
            } else if (NetworkErrors.CONNECTION_REFUSED.equals(outcome.networkError())) {
                bucketRefused[slot]++;
            }
            SecondMeasures m = measuresFor(second);
            FailureKind kind = FailureKind.of(outcome);
            if (kind == null) {
                m.successes++;
            } else {
                m.failures[kind.ordinal()]++;
            }
            if (status != null) {
                if (m.latency == null) m.latency = new int[LatencyHistogram.FINE.buckets()];
                m.latency[LatencyHistogram.FINE.bucketOf(outcome.responseTimeMs())]++;
            }
            m.inFlight(inFlight.updateAndGet(v -> v > 0 ? v - 1 : 0));
        }
    }

    /**
     * Nouvelle operation metier lancee (mesure V2) : creneau pris sur la porte de debit et etape remise au StepSender. Ce
     * n'est pas un envoi reseau confirme : la connexion du VU, un jeton CSRF ou une variable manquante peuvent l'arreter
     * avant (resultat NOT_SENT), et le client HTTP ne signale pas l'ecriture sur la connexion. Le rejeu d'une etape apres
     * un 429 est compte par throttleReplayLaunched, pas ici.
     */
    public void requestLaunched() {
        long now = inFlight.incrementAndGet();
        long second = elapsedSeconds();
        synchronized (bucketSecond) {
            SecondMeasures m = measuresFor(second);
            m.launched++;
            m.inFlight(now);
        }
    }

    /**
     * Rejeu d'une etape apres un 429 respecte (mesure V2) : nouveau creneau pris et etape remise au StepSender, comme
     * requestLaunched, mais ce n'est pas une nouvelle operation metier. Le 429 et le rejeu ont chacun leur resultat (record).
     */
    public void throttleReplayLaunched() {
        long now = inFlight.incrementAndGet();
        long second = elapsedSeconds();
        synchronized (bucketSecond) {
            SecondMeasures m = measuresFor(second);
            m.throttleReplays++;
            m.inFlight(now);
        }
    }

    /** Operation lancee, coupee par l'annulation sans reponse : ni resultat ni echec, elle n'est plus en cours. */
    public void requestDropped() {
        inFlight.updateAndGet(v -> v > 0 ? v - 1 : 0);
    }

    /**
     * Nouvel essai de l'etape dans le meme creneau, declenche par une reponse HTTP (401 du jeton de l'application, session
     * expiree, 403 avec un jeton CSRF) : compte cette reponse, qui n'a pas de resultat a elle (seul le resultat final de
     * l'etape est enregistre par record). Le nouvel essai lui-meme n'est compte ni ici ni dans launched : il peut
     * s'arreter avant l'envoi (reconnexion ou jeton refuse : resultat NOT_SENT).
     */
    public void retryTriggered() {
        long second = elapsedSeconds();
        synchronized (bucketSecond) {
            measuresFor(second).retries++;
        }
    }

    /** Operations metier lancees (nouvelles ou rejeux apres un 429) dont le resultat n'est pas encore connu. */
    public long inFlight() {
        return inFlight.get();
    }

    /**
     * Requete annexe lancee (connexion Session, jeton CSRF, jeton de l'application) : comptee juste avant l'appel au
     * client HTTP, ce n'est pas un envoi reseau confirme.
     */
    public void auxiliaryLaunched(AuxiliaryKind kind) {
        long second = elapsedSeconds();
        synchronized (bucketSecond) {
            measuresFor(second).auxLaunched[kind.ordinal()]++;
        }
    }

    /**
     * Requete annexe terminee : reussie ou non (reponse refusee, jeton absent, erreur reseau), et son temps. Coupee par
     * l'annulation sans reponse, elle n'est pas terminee : l'appelant ne l'enregistre pas (comme requestDropped).
     */
    public void auxiliaryCompleted(AuxiliaryKind kind, boolean ok, long responseTimeMs) {
        long second = elapsedSeconds();
        synchronized (bucketSecond) {
            SecondMeasures m = measuresFor(second);
            int k = kind.ordinal();
            m.auxCompleted[k]++;
            if (!ok) m.auxFailures[k]++;
            m.auxTimeTotal[k] += responseTimeMs;
            m.auxTimeMax[k] = Math.max(m.auxTimeMax[k], responseTimeMs);
        }
    }

    /** Retard d'un depart sur son creneau de la porte de debit (PacingGate.Lateness). */
    public void paceTaken(long lateNanos, boolean slept) {
        long micros = TimeUnit.NANOSECONDS.toMicros(Math.max(0, lateNanos));
        long second = elapsedSeconds();
        synchronized (bucketSecond) {
            SecondMeasures m = measuresFor(second);
            if (slept) {
                m.wakeups++;
                if (m.wakeLag == null) m.wakeLag = new int[LatencyHistogram.BUCKETS];
                m.wakeLag[LatencyHistogram.bucketOf(micros)]++;
                m.wakeLagMax = Math.max(m.wakeLagMax, micros);
            } else {
                m.lateTakes++;
                m.lateTakeMax = Math.max(m.lateTakeMax, micros);
            }
        }
    }

    /** Mesures V2 de la seconde (appelant : verrou bucketSecond tenu). */
    private SecondMeasures measuresFor(long second) {
        int slot = (int) (second % SLOTS);
        SecondMeasures m = measures[slot];
        if (m == null) {
            m = new SecondMeasures();
            measures[slot] = m;
        }
        if (m.second != second) m.reset(second);
        return m;
    }

    /** Mesures V2 d'une seconde. */
    private static final class SecondMeasures {
        long second = -1;
        long launched;
        long throttleReplays;
        long retries;
        long successes;
        final long[] failures = new long[FailureKind.values().length];
        /** Temps des reponses recues, classes de +5 % ; alloue a la premiere reponse. */
        int[] latency;
        boolean inFlightSeen;
        long inFlightMax;
        long inFlightLast;
        long virtualUsersStarted;
        final long[] auxLaunched = new long[AuxiliaryKind.values().length];
        final long[] auxCompleted = new long[AuxiliaryKind.values().length];
        final long[] auxFailures = new long[AuxiliaryKind.values().length];
        final long[] auxTimeTotal = new long[AuxiliaryKind.values().length];
        final long[] auxTimeMax = new long[AuxiliaryKind.values().length];
        long wakeups;
        /** Retards de reveil en microsecondes, classes de +15 % ; alloue au premier reveil. */
        int[] wakeLag;
        long wakeLagMax;
        long lateTakes;
        long lateTakeMax;

        void inFlight(long value) {
            inFlightSeen = true;
            inFlightMax = Math.max(inFlightMax, value);
            inFlightLast = value;
        }

        void reset(long newSecond) {
            second = newSecond;
            launched = 0;
            throttleReplays = 0;
            retries = 0;
            successes = 0;
            Arrays.fill(failures, 0);
            if (latency != null) Arrays.fill(latency, 0);
            inFlightSeen = false;
            inFlightMax = 0;
            inFlightLast = 0;
            virtualUsersStarted = 0;
            Arrays.fill(auxLaunched, 0);
            Arrays.fill(auxCompleted, 0);
            Arrays.fill(auxFailures, 0);
            Arrays.fill(auxTimeTotal, 0);
            Arrays.fill(auxTimeMax, 0);
            wakeups = 0;
            if (wakeLag != null) Arrays.fill(wakeLag, 0);
            wakeLagMax = 0;
            lateTakes = 0;
            lateTakeMax = 0;
        }
    }

    /**
     * Requetes annexes d'un type sur une fenetre : lancees, terminees (hors coupees par l'annulation sans reponse), en
     * echec, temps total et maximal (ms).
     */
    public record AuxiliaryCounts(long launched, long completed, long failures, long responseTimeTotalMs, long maxResponseTimeMs) {

        static final AuxiliaryCounts NONE = new AuxiliaryCounts(0, 0, 0, 0, 0);

        /** Temps moyen des requetes terminees, null sans requete terminee. */
        public Long avgResponseTimeMs() {
            return completed == 0 ? null : responseTimeTotalMs / completed;
        }
    }

    /**
     * Retard des departs sur la porte de debit : "wakeups" departs apres attente, retard de reveil P95 (a 15 % pres) et
     * maximal, en microsecondes ; "lateTakes" departs arrives apres leur creneau, et le plus grand de ces retards.
     */
    public record PaceLateness(long wakeups, Long wakeLagP95Micros, long wakeLagMaxMicros, long lateTakes, long lateTakeMaxMicros) {

        static final PaceLateness NONE = new PaceLateness(0, null, 0, 0, 0);
    }

    /**
     * Indices de reception des tentatives terminees sur une fenetre, vus du client seulement (FailureKind.ReceptionEvidence) :
     * "completedAttempts", tentatives confiees au client HTTP et terminees (= httpResponses + notReceived + indeterminate) ;
     * "httpResponses", une reponse HTTP est revenue (tous codes) ; "notReceived", la requete n'a pas pu atteindre
     * l'application (nom non resolu, connexion refusee) ; "indeterminate", recue ou non (delai depasse, connexion coupee,
     * erreur TLS, envoi interrompu). Une reponse HTTP prouve seulement qu'un serveur HTTP a repondu : l'application, ou un
     * intermediaire (proxy, repartiteur, passerelle : 502 / 503 / 504, 429 d'un limiteur en frontal) ; elle ne garantit
     * pas que l'application a recu ni traite la requete. Sans mesure cote cible, rien ici ne dit ce que la cible a recu.
     */
    public record ReceptionEvidenceCounts(long completedAttempts, long httpResponses, long notReceived, long indeterminate) {
    }

    /**
     * Mesures V2 d'une fenetre, sans effet sur la V1.
     * <ul>
     * <li>launched : nouvelles operations metier lancees, a la prise du creneau (requestLaunched) ; pas un envoi reseau confirme ;</li>
     * <li>throttleReplays : rejeux d'une etape apres un 429 respecte (nouveau creneau, hors launched) ;</li>
     * <li>retries : nouveaux essais dans le meme creneau, chacun declenche par une reponse (401, session expiree, 403 CSRF) ;</li>
     * <li>successes, failures par nature : resultats enregistres, un par creneau pris (429 respectes compris, en RATE_LIMITED) ;</li>
     * <li>p50Ms, p95Ms, p99Ms : temps des reponses recues, classes de 5 % (valeur rendue = borne haute de sa classe, au
     * plus 5 % au-dessus du temps reel) ; latencySamples : nombre de ces reponses. La precision de l'histogramme ne dit
     * rien de la confiance statistique : sous 20 reponses, P95 est la plus lente ; sous 100, P99 aussi. Le seuil minimal
     * d'echantillons est a fixer par l'algorithme qui les lit (P3) ;</li>
     * <li>inFlightMax, inFlightLast : operations lancees et pas encore terminees, maximum de la fenetre et derniere valeur
     * relevee (null sans evenement) ;</li>
     * <li>virtualUsersStarted : VUs crees.</li>
     * </ul>
     * Chaque evenement est compte dans la seconde ou il a lieu : sur une fenetre, les prises de creneau (launched +
     * throttleReplays) et les resultats ne s'egalent qu'une fois les operations en cours terminees.
     */
    public record Measures(long launched, long throttleReplays, long retries, long successes, Map<FailureKind, Long> failures, Long p50Ms,
            Long p95Ms, Long p99Ms, long latencySamples, Long inFlightMax, Long inFlightLast, long virtualUsersStarted,
            Map<AuxiliaryKind, AuxiliaryCounts> auxiliary, PaceLateness pace) {

        public static final Measures NONE = new Measures(0, 0, 0, 0, Map.of(), null, null, null, 0, null, null, 0, Map.of(),
                PaceLateness.NONE);

        public long failures(FailureKind kind) {
            return failures.getOrDefault(kind, 0L);
        }

        /** Echecs techniques (FailureKind.technical()). */
        public long technicalFailures() {
            long total = 0;
            for (Map.Entry<FailureKind, Long> e : failures.entrySet()) {
                if (e.getKey().technical()) total += e.getValue();
            }
            return total;
        }

        public AuxiliaryCounts auxiliary(AuxiliaryKind kind) {
            return auxiliary.getOrDefault(kind, AuxiliaryCounts.NONE);
        }

        /** Requetes annexes lancees, tous types (comptees juste avant l'appel HTTP). */
        public long auxiliaryLaunched() {
            return auxiliary.values().stream().mapToLong(AuxiliaryCounts::launched).sum();
        }

        /** Requetes annexes terminees, tous types (hors coupees par l'annulation sans reponse). */
        public long auxiliaryCompleted() {
            return auxiliary.values().stream().mapToLong(AuxiliaryCounts::completed).sum();
        }

        /** Resultats metier enregistres : un par creneau pris (nouvelle operation ou rejeu apres un 429). */
        public long results() {
            long total = successes;
            for (long n : failures.values()) total += n;
            return total;
        }

        /**
         * Indices de reception des tentatives metier terminees : la derniere tentative de chaque resultat enregistre (hors
         * NOT_SENT), plus chaque tentative suivie d'un nouvel essai dans le meme creneau (retries), qui a toujours eu une
         * reponse HTTP.
         */
        public ReceptionEvidenceCounts businessReceptionEvidence() {
            long httpResponses = successes + retries;
            long notReceived = 0;
            long indeterminate = 0;
            for (Map.Entry<FailureKind, Long> e : failures.entrySet()) {
                switch (e.getKey().receptionEvidence()) {
                    case HTTP_RESPONSE -> httpResponses += e.getValue();
                    case NOT_RECEIVED -> notReceived += e.getValue();
                    case INDETERMINATE -> indeterminate += e.getValue();
                    case NOT_SENT -> { }
                }
            }
            return new ReceptionEvidenceCounts(httpResponses + notReceived + indeterminate, httpResponses, notReceived, indeterminate);
        }

        /**
         * Tentatives confiees au client HTTP et terminees : metier (businessReceptionEvidence) et annexes terminees, sans
         * ventilation de la reception des annexes. Ni un nombre d'envois reseau confirmes, ni un nombre de requetes recues
         * par la cible.
         */
        public long completedAttemptsTotal() {
            return businessReceptionEvidence().completedAttempts() + auxiliaryCompleted();
        }
    }

    /**
     * Compteurs d'une fenetre ; "requests" et "failures" excluent les 429 respectes ("throttled").
     * responses / responseTimeTotalMs / p95Ms : reponses HTTP recues (tous codes) ; timeouts et connectionsRefused :
     * echecs reseau sans reponse ; tooManyRequests : tous les 429 ; unavailable : 502, 503 et 504.
     */
    public record Window(long requests, long failures, long throttled, long responses, long responseTimeTotalMs, Long p95Ms,
            long timeouts, long connectionsRefused, long tooManyRequests, long unavailable, int seconds, Measures measures) {

        /** Fenetre sans mesures V2. */
        public Window(long requests, long failures, long throttled, long responses, long responseTimeTotalMs, Long p95Ms,
                long timeouts, long connectionsRefused, long tooManyRequests, long unavailable, int seconds) {
            this(requests, failures, throttled, responses, responseTimeTotalMs, p95Ms, timeouts, connectionsRefused,
                    tooManyRequests, unavailable, seconds, Measures.NONE);
        }

        public Window(long requests, long failures, long throttled) {
            this(requests, failures, throttled, 0, 0, null, 0, 0, 0, 0, 0);
        }

        public Window(long requests, long failures) {
            this(requests, failures, 0);
        }

        /** Temps moyen des reponses recues, null sans reponse. */
        public Long avgResponseTimeMs() {
            return responses == 0 ? null : responseTimeTotalMs / responses;
        }

        /** Requetes terminees par seconde, 429 respectes compris. */
        public double throughputRps() {
            return seconds == 0 ? 0.0 : (requests + throttled) / (double) seconds;
        }
    }

    /** Fenetre glissante des dernieres secondes (seconde en cours comprise), bornee a [1, MAX_WINDOW_SECONDS]. */
    public Window recentWindow(int seconds) {
        int span = Math.max(1, Math.min(MAX_WINDOW_SECONDS, seconds));
        long nowSecond = elapsedSeconds();
        return window(nowSecond - span + 1, nowSecond + 1);
    }

    /** Fenetre des secondes [fromSecond, toSecond[ depuis le demarrage ; seules les MAX_WINDOW_SECONDS dernieres sont gardees. */
    public Window window(long fromSecond, long toSecond) {
        long n = 0;
        long f = 0;
        long t = 0;
        long responses = 0;
        long responseTime = 0;
        long timeouts = 0;
        long refused = 0;
        long tooMany = 0;
        long unavailable = 0;
        long[] latency = new long[LatencyHistogram.BUCKETS];
        synchronized (bucketSecond) {
            for (int i = 0; i < SLOTS; i++) {
                if (bucketCount[i] > 0 && bucketSecond[i] >= fromSecond && bucketSecond[i] < toSecond) {
                    n += bucketCount[i];
                    f += bucketFailures[i];
                    t += bucketThrottled[i];
                    responses += bucketResponses[i];
                    responseTime += bucketResponseTime[i];
                    timeouts += bucketTimeouts[i];
                    refused += bucketRefused[i];
                    tooMany += bucketTooManyRequests[i];
                    unavailable += bucketUnavailable[i];
                    if (bucketLatency[i] != null) {
                        for (int b = 0; b < latency.length; b++) latency[b] += bucketLatency[i][b];
                    }
                }
            }
        }
        int seconds = (int) Math.max(0, toSecond - fromSecond);
        return new Window(n - t, f, t, responses, responseTime, LatencyHistogram.percentile(latency, 95), timeouts, refused,
                tooMany, unavailable, seconds, measures(fromSecond, toSecond));
    }

    /** Mesures V2 des secondes [fromSecond, toSecond[. */
    private Measures measures(long fromSecond, long toSecond) {
        long launched = 0;
        long throttleReplays = 0;
        long retries = 0;
        long successes = 0;
        long[] failures = new long[FailureKind.values().length];
        long[] latency = new long[LatencyHistogram.FINE.buckets()];
        Long inFlightMax = null;
        Long inFlightLast = null;
        long lastInFlightSecond = -1;
        long started = 0;
        int kinds = AuxiliaryKind.values().length;
        long[] auxLaunched = new long[kinds];
        long[] auxCompleted = new long[kinds];
        long[] auxFailures = new long[kinds];
        long[] auxTimeTotal = new long[kinds];
        long[] auxTimeMax = new long[kinds];
        long wakeups = 0;
        long[] wakeLag = new long[LatencyHistogram.BUCKETS];
        long wakeLagMax = 0;
        long lateTakes = 0;
        long lateTakeMax = 0;
        synchronized (bucketSecond) {
            for (SecondMeasures m : measures) {
                if (m == null || m.second < fromSecond || m.second >= toSecond) continue;
                launched += m.launched;
                throttleReplays += m.throttleReplays;
                retries += m.retries;
                successes += m.successes;
                for (int k = 0; k < failures.length; k++) failures[k] += m.failures[k];
                if (m.latency != null) {
                    for (int b = 0; b < latency.length; b++) latency[b] += m.latency[b];
                }
                if (m.inFlightSeen) {
                    inFlightMax = inFlightMax == null ? m.inFlightMax : Math.max(inFlightMax, m.inFlightMax);
                    if (m.second > lastInFlightSecond) {
                        lastInFlightSecond = m.second;
                        inFlightLast = m.inFlightLast;
                    }
                }
                started += m.virtualUsersStarted;
                for (int k = 0; k < kinds; k++) {
                    auxLaunched[k] += m.auxLaunched[k];
                    auxCompleted[k] += m.auxCompleted[k];
                    auxFailures[k] += m.auxFailures[k];
                    auxTimeTotal[k] += m.auxTimeTotal[k];
                    auxTimeMax[k] = Math.max(auxTimeMax[k], m.auxTimeMax[k]);
                }
                wakeups += m.wakeups;
                if (m.wakeLag != null) {
                    for (int b = 0; b < wakeLag.length; b++) wakeLag[b] += m.wakeLag[b];
                }
                wakeLagMax = Math.max(wakeLagMax, m.wakeLagMax);
                lateTakes += m.lateTakes;
                lateTakeMax = Math.max(lateTakeMax, m.lateTakeMax);
            }
        }
        Map<FailureKind, Long> failuresByKind = new EnumMap<>(FailureKind.class);
        for (FailureKind kind : FailureKind.values()) failuresByKind.put(kind, failures[kind.ordinal()]);
        Map<AuxiliaryKind, AuxiliaryCounts> auxiliary = new EnumMap<>(AuxiliaryKind.class);
        for (AuxiliaryKind kind : AuxiliaryKind.values()) {
            int k = kind.ordinal();
            auxiliary.put(kind, new AuxiliaryCounts(auxLaunched[k], auxCompleted[k], auxFailures[k], auxTimeTotal[k], auxTimeMax[k]));
        }
        long latencySamples = 0;
        for (long n : latency) latencySamples += n;
        return new Measures(launched, throttleReplays, retries, successes, Map.copyOf(failuresByKind),
                LatencyHistogram.FINE.percentile(latency, 50), LatencyHistogram.FINE.percentile(latency, 95),
                LatencyHistogram.FINE.percentile(latency, 99), latencySamples, inFlightMax, inFlightLast, started, Map.copyOf(auxiliary),
                new PaceLateness(wakeups, LatencyHistogram.percentile(wakeLag, 95), wakeLagMax, lateTakes, lateTakeMax));
    }

    /** Niveau de charge d'une seconde : utilisateurs virtuels actifs et debit offert (req/s). */
    public record LoadLevel(long second, int activeVirtualUsers, double offeredRps) {
    }

    /** Note le niveau de charge de la seconde en cours (mode stress) ; un nouvel appel dans la meme seconde le remplace. */
    public void recordLoadLevel(double offeredRps) {
        long second = elapsedSeconds();
        synchronized (bucketSecond) {
            int slot = (int) (second % SLOTS);
            loadSecond[slot] = second;
            loadVirtualUsers[slot] = Math.max(0, activeVirtualUsers.get());
            loadOfferedRps[slot] = offeredRps;
        }
    }

    /** Niveau de charge note pour cette seconde, null s'il n'a pas ete note ou n'est plus en memoire. */
    public LoadLevel loadLevelAt(long second) {
        if (second < 0) return null;
        synchronized (bucketSecond) {
            int slot = (int) (second % SLOTS);
            return loadSecond[slot] == second ? new LoadLevel(second, loadVirtualUsers[slot], loadOfferedRps[slot]) : null;
        }
    }

    public Snapshot snapshot() {
        long elapsedNanos = nanoClock.getAsLong() - startedNanos;
        long nowSecond = TimeUnit.NANOSECONDS.toSeconds(elapsedNanos);
        long recent = 0;
        synchronized (bucketSecond) {
            for (int i = 0; i < SLOTS; i++) {
                if (bucketCount[i] > 0 && bucketSecond[i] > nowSecond - WINDOW_SECONDS && bucketSecond[i] <= nowSecond) {
                    recent += bucketCount[i];
                }
            }
        }
        // Au debut, fenetre ramenee au temps ecoule.
        double windowSeconds = Math.min(WINDOW_SECONDS, Math.max(1.0, elapsedNanos / 1e9));
        long total = requests.sum();
        List<StepSnapshot> stepSnapshots = steps.stream().map(s -> {
            long n = s.requests.sum();
            return new StepSnapshot(s.spec.stepId() == null ? null : s.spec.stepId().toString(), s.spec.name(),
                    s.spec.method() == null ? null : s.spec.method().name(), n, s.successes.sum(), s.failures.sum(),
                    n == 0 ? null : s.responseTimeTotal.sum() / n);
        }).toList();
        return new Snapshot(TimeUnit.NANOSECONDS.toMillis(elapsedNanos), Math.max(0, activeVirtualUsers.get()),
                startedVirtualUsers.get(), completedIterations.sum(), total, successes.sum(), failures.sum(),
                Math.round(recent / windowSeconds * 10) / 10.0, total == 0 ? null : responseTimeTotal.sum() / total,
                stepSnapshots);
    }
}

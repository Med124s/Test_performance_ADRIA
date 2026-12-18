package com.loadpilot.backend.service.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.loadpilot.backend.enums.CsrfScope;
import com.loadpilot.backend.enums.CsrfTokenSource;
import com.loadpilot.backend.service.auth.ApplicationAuthSpec;
import com.loadpilot.backend.service.auth.CsrfSpec;
import com.loadpilot.backend.service.http.NetworkErrors;
import com.loadpilot.backend.service.http.NetworkProfile;
import com.loadpilot.backend.service.http.ProxyAuthorization;
import java.io.IOException;
import java.net.CookieHandler;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * Protection CSRF a l'execution, commune au moteur et au test d'un scenario : requetes concernees, recuperation du jeton
 * avec le client, les cookies et l'authentification de l'utilisateur virtuel, en-tete ajoute. Le jeton vit dans le
 * VariableContext de l'utilisateur virtuel (${csrfToken}) et s'oublie avec ses cookies au debut de chaque iteration.
 * Portee partagee : un seul jeton pour l'execution, lie au jeton de la Connexion auto ou d'OAuth2 (recupere de nouveau apres
 * son renouvellement). Un 403 obtenu avec un jeton le fait oublier (renewAfter) : l'appelant rejoue une fois.
 * La requete de recuperation ne compte pas dans les resultats ; elle est comptee a part (Counters).
 */
public final class CsrfProtection {

    public static final String TOKEN_VARIABLE = "csrfToken";
    private static final String MARKER = "${" + TOKEN_VARIABLE + "}";

    /** Jeton obtenu, ou raison de l'echec et code HTTP de la recuperation (null sans reponse). */
    record Fetch(String token, String error, Integer httpStatus) {
        boolean ok() {
            return token != null;
        }

        static Fetch failed(String error, Integer httpStatus) {
            return new Fetch(null, error, httpStatus);
        }
    }

    /** Requetes de recuperation envoyees, recuperations sans jeton, renouvellements apres un 403. */
    public record Counters(long fetches, long failures, long renewals) {
    }

    /** Jeton partage et generation de la Connexion auto avec laquelle il a ete obtenu. */
    private record SharedToken(String token, long authGeneration) {
    }

    /** Pause minimale entre deux recuperations du jeton partage apres un echec (meme regle que la reconnexion). */
    static final long SHARED_RETRY_COOLDOWN_NANOS = RenewableApplicationAuth.RETRY_COOLDOWN_NANOS;

    private final CsrfSpec spec;
    private final ObjectMapper objectMapper;
    private final ProxyAuthorization proxyAuthorization;
    private final long timeoutSeconds;
    private final LongSupplier nanoClock;
    private final AtomicLong fetches = new AtomicLong();
    private final AtomicLong failures = new AtomicLong();
    private final AtomicLong renewals = new AtomicLong();
    /** Compteurs par seconde de l'execution (mesures V2) ; null hors execution (test de connexion). */
    private volatile LiveStats live;
    /** Execution annulee (mesures V2). */
    private volatile BooleanSupplier cancelled = () -> false;
    // Portee partagee : jeton en vigueur et dernier echec (rendu tel quel pendant la pause).
    private final ReentrantLock sharedLock = new ReentrantLock();
    private volatile SharedToken shared;
    private Fetch sharedFailure;
    private long sharedFailureAuthGeneration;
    private long sharedFailedAtNanos;

    CsrfProtection(CsrfSpec spec, ObjectMapper objectMapper, ProxyAuthorization proxyAuthorization, long timeoutSeconds) {
        this(spec, objectMapper, proxyAuthorization, timeoutSeconds, System::nanoTime);
    }

    CsrfProtection(CsrfSpec spec, ObjectMapper objectMapper, ProxyAuthorization proxyAuthorization, long timeoutSeconds,
            LongSupplier nanoClock) {
        this.spec = spec;
        this.objectMapper = objectMapper;
        this.proxyAuthorization = proxyAuthorization;
        this.timeoutSeconds = timeoutSeconds;
        this.nanoClock = nanoClock;
    }

    /** Protection de l'application ; null si elle est desactivee. */
    static CsrfProtection of(ApplicationAuthSpec auth, ObjectMapper objectMapper, ProxyAuthorization proxyAuthorization, long timeoutSeconds) {
        return auth == null || auth.csrf() == null ? null : new CsrfProtection(auth.csrf(), objectMapper, proxyAuthorization, timeoutSeconds);
    }

    CsrfSpec spec() {
        return spec;
    }

    /**
     * Test de connexion de l'application : jeton recupere comme par un nouvel utilisateur virtuel (client et cookies
     * neufs, authentification "auth") ; message d'echec, ou null s'il est obtenu.
     */
    public static String check(ApplicationAuthSpec spec, ResolvedAuth auth, String applicationBaseUrl, NetworkProfile network,
            ObjectMapper objectMapper, long timeoutSeconds) {
        CsrfProtection csrf = of(spec, objectMapper, ProxyAuthorization.current(), timeoutSeconds);
        if (csrf == null) return null;
        VirtualUserClients clients = new VirtualUserClients(new VirtualUserCookieJar(), network, timeoutSeconds);
        try {
            Fetch fetch = csrf.fetch(clients.following(), clients.cookies(), applicationBaseUrl, auth, network);
            return fetch.ok() ? null : fetch.error();
        } finally {
            clients.shutdownNow();
        }
    }

    /** Compteurs de l'execution (jeton deja en cookie : aucune requete de recuperation). */
    Counters counters() {
        return new Counters(fetches.get(), failures.get(), renewals.get());
    }

    /**
     * Recuperations lancees a partir de maintenant comptees aussi par seconde dans "stats" (requetes annexes, D15) ; une
     * recuperation coupee par l'annulation ("cancelled") sans reponse n'y est ni terminee ni en echec.
     */
    void measureIn(LiveStats stats, BooleanSupplier cancelled) {
        this.cancelled = cancelled;
        this.live = stats;
    }

    private boolean shared() {
        return spec.scope() == CsrfScope.SHARED;
    }

    /**
     * Jeton a envoyer, recupere au besoin et range dans ${csrfToken} : celui de l'utilisateur virtuel, ou le jeton partage
     * (recupere une seule fois, et de nouveau si la Connexion auto "authGeneration" est plus recente que la sienne).
     */
    Fetch obtain(HttpClient client, CookieHandler cookies, String applicationBaseUrl, ResolvedAuth auth, NetworkProfile network,
            VariableContext variables, long authGeneration) {
        Fetch result;
        if (!shared()) {
            if (variables.csrfToken() != null) return new Fetch(variables.csrfToken(), null, null);
            result = fetch(client, cookies, applicationBaseUrl, auth, network);
        } else {
            result = obtainShared(client, cookies, applicationBaseUrl, auth, network, authGeneration);
        }
        if (result.ok()) variables.updateCsrfToken(result.token());
        return result;
    }

    private Fetch obtainShared(HttpClient client, CookieHandler cookies, String applicationBaseUrl, ResolvedAuth auth,
            NetworkProfile network, long authGeneration) {
        // Un VU encore sur l'ancienne connexion garde le jeton recent : son 401 renouvellera d'abord sa connexion.
        SharedToken now = shared;
        if (now != null && now.authGeneration() >= authGeneration) return new Fetch(now.token(), null, null);
        sharedLock.lock();
        try {
            now = shared;
            if (now != null && now.authGeneration() >= authGeneration) return new Fetch(now.token(), null, null);
            // Echec recent avec cette connexion : pas de nouvelle requete pendant la pause.
            if (sharedFailure != null && sharedFailureAuthGeneration == authGeneration
                    && nanoClock.getAsLong() - sharedFailedAtNanos < SHARED_RETRY_COOLDOWN_NANOS) {
                return sharedFailure;
            }
            Fetch fetched = fetch(client, cookies, applicationBaseUrl, auth, network);
            if (fetched.ok()) {
                shared = new SharedToken(fetched.token(), authGeneration);
                sharedFailure = null;
            } else {
                sharedFailure = fetched;
                sharedFailureAuthGeneration = authGeneration;
                sharedFailedAtNanos = nanoClock.getAsLong();
            }
            return fetched;
        } finally {
            sharedLock.unlock();
        }
    }

    /**
     * 403 obtenu avec le jeton "used" : il est oublie (jeton partage : seulement s'il est encore en vigueur, un autre VU a
     * pu le renouveler entre-temps) ; l'appelant rejoue une fois avec le jeton suivant.
     */
    void renewAfter(String used, VariableContext variables) {
        if (used.equals(variables.csrfToken())) variables.updateCsrfToken(null);
        if (!shared()) {
            renewals.incrementAndGet();
            return;
        }
        sharedLock.lock();
        try {
            SharedToken now = shared;
            if (now != null && now.token().equals(used)) {
                shared = null;
                renewals.incrementAndGet();
            }
        } finally {
            sharedLock.unlock();
        }
    }

    /** Une requete de l'utilisateur virtuel avec la connexion "authGeneration". */
    Attempt attempt(long authGeneration) {
        return new Attempt(this, authGeneration);
    }

    /** Une requete : connexion utilisee et jeton envoye (en-tete ou ${csrfToken}), qu'un 403 fait renouveler. */
    static final class Attempt {
        private final CsrfProtection protection;
        private final long authGeneration;
        private String sent;

        private Attempt(CsrfProtection protection, long authGeneration) {
            this.protection = protection;
            this.authGeneration = authGeneration;
        }

        Fetch obtain(HttpClient client, CookieHandler cookies, String applicationBaseUrl, ResolvedAuth auth, NetworkProfile network,
                VariableContext variables) {
            Fetch fetch = protection.obtain(client, cookies, applicationBaseUrl, auth, network, variables, authGeneration);
            if (fetch.ok()) sent = fetch.token();
            return fetch;
        }

        boolean concerns(StepExecutionSpec step, String url, String applicationBaseUrl, Set<String> stepHeaderNames) {
            return protection.concerns(step, url, applicationBaseUrl, stepHeaderNames);
        }

        ResolvedAuth withToken(ResolvedAuth auth, String token) {
            return protection.withToken(auth, token);
        }

        /** Jeton envoye par la requete ; null si elle n'en portait pas. */
        String sent() {
            return sent;
        }
    }

    /** Connexion auto renouvelee : le jeton de l'utilisateur virtuel est oublie (le jeton partage suit la generation). */
    void afterLogin(VariableContext variables) {
        if (!shared()) variables.updateCsrfToken(null);
    }

    /** L'etape utilise ${csrfToken} : le jeton doit etre connu avant de construire la requete. */
    static boolean usesVariable(StepExecutionSpec step) {
        for (String template : new String[] {step.url(), step.headers(), step.body(), step.pathParams(), step.queryParams()}) {
            if (template != null && template.contains(MARKER)) return true;
        }
        return false;
    }

    /**
     * La requete porte le jeton : methode concernee, meme origine que l'application (jamais vers un autre hote), et
     * en-tete que l'etape ne definit pas elle-meme.
     */
    boolean concerns(StepExecutionSpec step, String url, String applicationBaseUrl, Set<String> stepHeaderNames) {
        if (!spec.concerns(step.method()) || !sameOrigin(url, applicationBaseUrl)) return false;
        String header = spec.headerName().toLowerCase(Locale.ROOT);
        return stepHeaderNames.stream().noneMatch(n -> n.toLowerCase(Locale.ROOT).equals(header));
    }

    /** Authentification avec l'en-tete du jeton en plus. */
    ResolvedAuth withToken(ResolvedAuth auth, String token) {
        return auth.withHeader(spec.headerName(), token);
    }

    /**
     * Jeton de l'utilisateur virtuel : cookie deja pose (source Cookie), sinon GET sur l'endpoint avec son client (donc
     * ses cookies : la session ouverte ici sert aux etapes suivantes) et l'authentification de l'application.
     */
    Fetch fetch(HttpClient client, CookieHandler cookies, String applicationBaseUrl, ResolvedAuth auth, NetworkProfile network) {
        String path = spec.fetchPath();
        String fetchUrl;
        try {
            fetchUrl = auth.applyToUrl(UrlResolver.resolve(applicationBaseUrl, path));
        } catch (IllegalArgumentException e) {
            failures.incrementAndGet();
            return Fetch.failed("Jeton CSRF : URL invalide (" + path + ")", null);
        }
        if (spec.tokenSource() == CsrfTokenSource.COOKIE) {
            String already = cookie(cookies, fetchUrl, spec.tokenLocation());
            if (already != null) return new Fetch(already, null, null);
        }
        fetches.incrementAndGet();
        LiveStats stats = live;
        if (stats != null) stats.auxiliaryLaunched(AuxiliaryKind.CSRF_TOKEN);
        long launchedAt = System.nanoTime();
        Fetch fetch = send(client, cookies, fetchUrl, path, auth, network);
        // Coupee par l'annulation, sans reponse : ni terminee ni en echec, comme la requete metier (VirtualUserLoop).
        if (stats != null && !(fetch.httpStatus() == null && cancelled.getAsBoolean())) {
            stats.auxiliaryCompleted(AuxiliaryKind.CSRF_TOKEN, fetch.ok(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - launchedAt));
        }
        return fetch;
    }

    /** Requete de recuperation, puis lecture du jeton (voir fetch). */
    private Fetch send(HttpClient client, CookieHandler cookies, String fetchUrl, String path, ResolvedAuth auth, NetworkProfile network) {
        HttpResponse<String> response;
        try {
            URI uri = URI.create(fetchUrl);
            HttpRequest.Builder builder = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(timeoutSeconds)).GET();
            auth.applyHeaders(builder, Set.of());
            network.applyTo(builder, uri, proxyAuthorization);
            boolean readBody = spec.tokenSource() == CsrfTokenSource.JSON || spec.tokenSource() == CsrfTokenSource.HTML;
            response = client.send(builder.build(), readBody ? HttpResponse.BodyHandlers.ofString() : HttpResponse.BodyHandlers.replacing(null));
        } catch (IOException e) {
            failures.incrementAndGet();
            return Fetch.failed("Jeton CSRF : GET " + path + " impossible, " + NetworkErrors.describe(e, timeoutSeconds), null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failures.incrementAndGet();
            return Fetch.failed("Jeton CSRF : récupération interrompue", null);
        } catch (IllegalArgumentException e) {
            failures.incrementAndGet();
            return Fetch.failed("Jeton CSRF : URL invalide (" + path + ")", null);
        }

        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            failures.incrementAndGet();
            return Fetch.failed("Jeton CSRF : GET " + path + " a répondu HTTP " + status + " (attendu 2xx)", status);
        }
        String location = spec.tokenLocation();
        String token;
        String reason;
        switch (spec.tokenSource()) {
            case HEADER -> {
                token = ResponseHeaderExtractor.extract(response.headers(), location);
                reason = token == null ? ResponseHeaderExtractor.explain(response.headers(), location) : null;
            }
            case COOKIE -> {
                // Pot de l'utilisateur virtuel, sinon Set-Cookie de la reponse (cookie refuse par le pot : domaine, Secure...).
                String fromJar = cookie(cookies, fetchUrl, location);
                token = fromJar != null ? fromJar : ResponseHeaderExtractor.extract(response.headers(), ResponseHeaderExtractor.SET_COOKIE + ":" + location);
                reason = token == null ? "aucun cookie « " + location + " » posé par la réponse" : null;
            }
            case JSON -> {
                token = JsonPathExtractor.extract(objectMapper, response.body(), location);
                reason = token == null ? JsonPathExtractor.explain(objectMapper, response.body(), location) : null;
            }
            case HTML -> {
                HtmlExtractor.Match match = HtmlExtractor.find(response.body(), location);
                token = match.value();
                reason = match.reason();
            }
            default -> throw new IllegalStateException("Source de jeton CSRF inconnue : " + spec.tokenSource());
        }
        if (token == null || token.isBlank()) {
            failures.incrementAndGet();
            return Fetch.failed("Jeton CSRF introuvable après GET " + path + " : " + (reason != null ? reason : "valeur vide"), status);
        }
        return new Fetch(token, null, status);
    }

    /** Valeur du cookie "name" que le pot enverrait a "url", ou null. */
    static String cookie(CookieHandler cookies, String url, String name) {
        if (cookies == null) return null;
        try {
            Map<String, List<String>> headers = cookies.get(URI.create(url), Map.of());
            for (List<String> values : headers.values()) {
                for (String value : values) {
                    for (String pair : value.split(";")) {
                        int equals = pair.indexOf('=');
                        if (equals > 0 && pair.substring(0, equals).trim().equals(name)) {
                            String v = pair.substring(equals + 1).trim();
                            if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) v = v.substring(1, v.length() - 1);
                            return v.isEmpty() ? null : v;
                        }
                    }
                }
            }
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
        return null;
    }

    /** Meme schema, hote et port (ports par defaut compris) ; false si l'une des URL est invalide. */
    static boolean sameOrigin(String url, String applicationBaseUrl) {
        try {
            URI a = URI.create(url);
            URI b = URI.create(applicationBaseUrl);
            if (a.getScheme() == null || b.getScheme() == null || a.getHost() == null || b.getHost() == null) return false;
            return a.getScheme().equalsIgnoreCase(b.getScheme()) && a.getHost().equalsIgnoreCase(b.getHost()) && port(a) == port(b);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static int port(URI uri) {
        if (uri.getPort() >= 0) return uri.getPort();
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }
}

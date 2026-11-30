package com.loadpilot.backend.service.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.util.concurrent.atomic.AtomicLong;

/**
 * Protection CSRF a l'execution, commune au moteur et au test d'un scenario : requetes concernees, recuperation du jeton
 * avec le client, les cookies et l'authentification de l'utilisateur virtuel, en-tete ajoute. Le jeton vit dans le
 * VariableContext de l'utilisateur virtuel (${csrfToken}) et s'oublie avec ses cookies au debut de chaque iteration.
 * La requete de recuperation ne compte pas dans les resultats ; elle est comptee a part (fetches, failures).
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

    private final CsrfSpec spec;
    private final ObjectMapper objectMapper;
    private final ProxyAuthorization proxyAuthorization;
    private final long timeoutSeconds;
    private final AtomicLong fetches = new AtomicLong();
    private final AtomicLong failures = new AtomicLong();

    CsrfProtection(CsrfSpec spec, ObjectMapper objectMapper, ProxyAuthorization proxyAuthorization, long timeoutSeconds) {
        this.spec = spec;
        this.objectMapper = objectMapper;
        this.proxyAuthorization = proxyAuthorization;
        this.timeoutSeconds = timeoutSeconds;
    }

    /** Protection de l'application ; null si elle est desactivee. */
    static CsrfProtection of(ApplicationAuthSpec auth, ObjectMapper objectMapper, ProxyAuthorization proxyAuthorization, long timeoutSeconds) {
        return auth == null || auth.csrf() == null ? null : new CsrfProtection(auth.csrf(), objectMapper, proxyAuthorization, timeoutSeconds);
    }

    CsrfSpec spec() {
        return spec;
    }

    /** Requetes de recuperation envoyees (jeton deja en cookie : aucune). */
    long fetches() {
        return fetches.get();
    }

    /** Recuperations sans jeton. */
    long failures() {
        return failures.get();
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

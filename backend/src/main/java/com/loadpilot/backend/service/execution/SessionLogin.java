package com.loadpilot.backend.service.execution;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.loadpilot.backend.enums.ApplicationAuthType;
import com.loadpilot.backend.enums.LoginBodyFormat;
import com.loadpilot.backend.service.auth.ApplicationAuthConfig;
import com.loadpilot.backend.service.auth.ApplicationAuthSpec;
import com.loadpilot.backend.service.http.NetworkErrors;
import com.loadpilot.backend.service.http.NetworkProfile;
import com.loadpilot.backend.service.http.ProxyAuthorization;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * Mode Session : chaque utilisateur virtuel se connecte avec son propre client, donc son propre pot de cookies, ou
 * arrive la session de l'application. La session est gardee d'une iteration a l'autre (sauf option de reconnexion) ;
 * une expiration (401, ou redirection vers la page de connexion) fait reconnecter le VU. Les requetes de connexion ne
 * comptent pas dans les resultats : elles sont comptees a part (Counters). Etat d'un VU : VirtualUserLogin.
 */
public final class SessionLogin {

    /** Requetes de connexion envoyees (connexion d'essai comprise), connexions echouees, reconnexions apres une expiration. */
    public record Counters(long logins, long failures, long renewals) {
    }

    /** Cause d'une connexion echouee. */
    public enum Failure {
        /** Endpoint injoignable (reseau, DNS, delai). */
        UNREACHABLE,
        /** Reponse hors 2xx/3xx (voir httpStatus). */
        REJECTED,
        /** Redirection vers la page de connexion (identifiants refuses par un formulaire). */
        REDIRECTED_TO_LOGIN,
        /** Cookie de session attendu absent. */
        COOKIE_MISSING,
        /** Corps ou URL inutilisable, variable introuvable : aucune requete envoyee. */
        CONFIGURATION,
        /** Connexion protegee par CSRF : jeton non obtenu avant la connexion (aucune requete de connexion envoyee). */
        CSRF
    }

    /** Resultat d'une connexion : error null = session ouverte ; httpStatus de la reponse (null sans reponse). */
    public record Attempt(String error, Failure failure, Integer httpStatus) {
        public boolean ok() {
            return error == null;
        }
    }

    /** Test de connexion de l'application : connexion, endpoint de verification (null s'il n'est pas indique) et jeton CSRF. */
    public record Verification(Attempt login, long loginMs, Integer verificationStatus, boolean verificationRedirectedToLogin,
            String verificationError, String csrfError) {
    }

    /** Pause minimale entre deux connexions d'un VU apres un echec (meme regle que la Connexion auto). */
    static final long RETRY_COOLDOWN_NANOS = RenewableApplicationAuth.RETRY_COOLDOWN_NANOS;

    private final ApplicationAuthConfig config;
    private final String applicationBaseUrl;
    private final NetworkProfile network;
    private final ObjectMapper objectMapper;
    private final ProxyAuthorization proxyAuthorization;
    private final long timeoutSeconds;
    private final long retryCooldownNanos;
    /** Protection CSRF de l'execution, si la connexion la porte aussi (CsrfSpec.login) ; sinon null. */
    private final CsrfProtection loginCsrf;
    /** Page de connexion (redirection = session expiree) ; null si son chemin est invalide. */
    private final URI loginPage;
    private final AtomicLong logins = new AtomicLong();
    private final AtomicLong failures = new AtomicLong();
    private final AtomicLong renewals = new AtomicLong();
    /** Compteurs par seconde de l'execution (mesures V2) ; null avant le demarrage des VUs (connexion d'essai). */
    private volatile LiveStats live;
    /** Execution annulee (mesures V2). */
    private volatile BooleanSupplier cancelled = () -> false;

    SessionLogin(ApplicationAuthConfig config, String applicationBaseUrl, NetworkProfile network, ObjectMapper objectMapper,
            ProxyAuthorization proxyAuthorization, long timeoutSeconds, long retryCooldownNanos, CsrfProtection csrf) {
        this.config = config;
        this.loginCsrf = csrf != null && csrf.spec().login() ? csrf : null;
        this.applicationBaseUrl = applicationBaseUrl;
        this.network = network == null ? NetworkProfile.inherit() : network;
        this.objectMapper = objectMapper;
        this.proxyAuthorization = proxyAuthorization;
        this.timeoutSeconds = timeoutSeconds;
        this.retryCooldownNanos = retryCooldownNanos;
        String page = config.loginPagePath() != null && !config.loginPagePath().isBlank() ? config.loginPagePath() : config.loginPath();
        URI pageUri;
        try {
            pageUri = URI.create(UrlResolver.resolve(applicationBaseUrl, page));
        } catch (IllegalArgumentException | NullPointerException e) {
            pageUri = null;
        }
        this.loginPage = pageUri;
    }

    /**
     * Connexion du mode Session de l'application ; null dans les autres modes. "csrf" : protection CSRF de l'execution
     * (null = desactivee), dont le jeton accompagne aussi la connexion si l'application le demande.
     */
    static SessionLogin of(ApplicationAuthSpec spec, String applicationBaseUrl, NetworkProfile network, ObjectMapper objectMapper,
            ProxyAuthorization proxyAuthorization, long timeoutSeconds, CsrfProtection csrf) {
        return of(spec, applicationBaseUrl, network, objectMapper, proxyAuthorization, timeoutSeconds, RETRY_COOLDOWN_NANOS, csrf);
    }

    static SessionLogin of(ApplicationAuthSpec spec, String applicationBaseUrl, NetworkProfile network, ObjectMapper objectMapper,
            ProxyAuthorization proxyAuthorization, long timeoutSeconds, long retryCooldownNanos, CsrfProtection csrf) {
        if (spec == null || spec.type() != ApplicationAuthType.SESSION_LOGIN) return null;
        return new SessionLogin(spec.config(), applicationBaseUrl, network, objectMapper, proxyAuthorization, timeoutSeconds,
                retryCooldownNanos, csrf);
    }

    Counters counters() {
        return new Counters(logins.get(), failures.get(), renewals.get());
    }

    /**
     * Connexions lancees a partir de maintenant comptees aussi par seconde dans "stats" (requetes annexes, D15) ; une
     * connexion coupee par l'annulation ("cancelled") sans reponse n'y est ni terminee ni en echec.
     */
    void measureIn(LiveStats stats, BooleanSupplier cancelled) {
        this.cancelled = cancelled;
        this.live = stats;
    }

    boolean reloginEachIteration() {
        return Boolean.TRUE.equals(config.reloginEachIteration());
    }

    long retryCooldownNanos() {
        return retryCooldownNanos;
    }

    String loginPath() {
        return config.loginPath();
    }

    /** Reconnexion reussie apres une expiration. */
    void renewed() {
        renewals.incrementAndGet();
    }

    /**
     * Connexion avec le client sans redirection "client" et le pot "cookies" d'un utilisateur virtuel (session precedente
     * oubliee) ; "lookup" : variables ${...} du corps. Connexion protegee par CSRF : jeton recupere juste avant avec
     * "fetchClient" (qui suit les redirections) et ces cookies, envoye dans son en-tete, jamais reutilise ensuite (une
     * application peut le changer a la connexion). Reussie : 2xx, ou 3xx qui ne ramene pas a la page de connexion, et
     * cookie de session pose s'il est indique ; les cookies presents sont alors gardes d'une iteration a l'autre.
     */
    Attempt login(HttpClient client, HttpClient fetchClient, VirtualUserCookieJar cookies, Function<String, String> lookup) {
        cookies.forgetSession();
        String path = config.loginPath();
        Body body = body(lookup);
        if (body.error() != null) return fail(Failure.CONFIGURATION, body.error(), null);
        String loginUrl;
        try {
            loginUrl = UrlResolver.resolve(applicationBaseUrl, path);
        } catch (RuntimeException e) {
            return fail(Failure.CONFIGURATION, "URL de connexion invalide (" + path + ")", null);
        }
        // Jamais vers une autre origine que l'application (meme regle que les etapes).
        String csrfToken = null;
        if (loginCsrf != null && CsrfProtection.sameOrigin(loginUrl, applicationBaseUrl)) {
            CsrfProtection.Fetch fetch = loginCsrf.fetch(fetchClient, cookies, applicationBaseUrl, ResolvedAuth.none(), network);
            if (!fetch.ok()) return fail(Failure.CSRF, "jeton CSRF de la connexion non obtenu (" + uncapitalize(fetch.error()) + ")", null);
            csrfToken = fetch.token();
        }
        logins.incrementAndGet();
        LiveStats stats = live;
        if (stats != null) stats.auxiliaryLaunched(AuxiliaryKind.SESSION_LOGIN);
        long launchedAt = System.nanoTime();
        Attempt attempt = send(client, loginUrl, path, body, csrfToken, cookies);
        // Coupee par l'annulation, sans reponse : ni terminee ni en echec, comme la requete metier (VirtualUserLoop).
        if (stats != null && !(attempt.httpStatus() == null && cancelled.getAsBoolean())) {
            stats.auxiliaryCompleted(AuxiliaryKind.SESSION_LOGIN, attempt.ok(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - launchedAt));
        }
        return attempt;
    }

    /** Requete de connexion, puis lecture de son resultat (voir login). */
    private Attempt send(HttpClient client, String loginUrl, String path, Body body, String csrfToken, VirtualUserCookieJar cookies) {
        HttpResponse<Void> response;
        try {
            URI uri = URI.create(loginUrl);
            HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Content-Type", body.contentType())
                    .header("Accept", config.loginBodyFormat() == LoginBodyFormat.FORM
                            ? "text/html,application/xhtml+xml,*/*;q=0.8" : "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.text()));
            if (csrfToken != null) builder.header(loginCsrf.spec().headerName(), csrfToken);
            network.applyTo(builder, uri, proxyAuthorization);
            response = client.send(builder.build(), HttpResponse.BodyHandlers.discarding());
        } catch (IOException e) {
            return fail(Failure.UNREACHABLE, "connexion impossible, " + NetworkErrors.describe(e, timeoutSeconds) + " sur " + path, null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return fail(Failure.UNREACHABLE, "connexion interrompue", null);
        } catch (IllegalArgumentException | NullPointerException e) {
            return fail(Failure.CONFIGURATION, "URL de connexion invalide (" + path + ")", null);
        }

        int status = response.statusCode();
        if (status >= 300 && status < 400) {
            URI target = location(response);
            if (isLoginPage(target)) {
                return fail(Failure.REDIRECTED_TO_LOGIN, "connexion refusée : redirection vers la page de connexion "
                        + target.getPath() + " (identifiants refusés ?)", status);
            }
        } else if (status < 200 || status >= 300) {
            return fail(Failure.REJECTED, "connexion refusée (" + status + ") sur " + path
                    + (csrfToken != null && status == 403 ? ", malgré le jeton CSRF envoyé" : ""), status);
        }
        String cookieName = config.sessionCookieName();
        if (cookieName != null && !cookieName.isBlank() && !cookies.contains(cookieName.trim())) {
            return fail(Failure.COOKIE_MISSING, "cookie de session « " + cookieName.trim() + " » non posé par la connexion (HTTP "
                    + status + ")", status);
        }
        cookies.keepAsSession();
        return new Attempt(null, null, status);
    }

    /** Connexion d'essai avant le demarrage des utilisateurs virtuels (client et cookies neufs, session aussitot oubliee). */
    Attempt probe(Function<String, String> lookup) {
        VirtualUserClients clients = new VirtualUserClients(new VirtualUserCookieJar(), network, timeoutSeconds);
        try {
            return login(clients.notFollowing(), clients.following(), clients.cookies(), lookup);
        } finally {
            clients.shutdownNow();
        }
    }

    /**
     * Test de connexion de l'application : connexion comme un nouvel utilisateur virtuel (sans variables de scenario),
     * GET sur l'endpoint de verification avec ses cookies s'il est indique, puis jeton CSRF avec ces memes cookies.
     */
    public static Verification verify(ApplicationAuthSpec spec, String applicationBaseUrl, NetworkProfile network,
            ObjectMapper objectMapper, long timeoutSeconds) {
        ProxyAuthorization proxy = ProxyAuthorization.current();
        CsrfProtection csrf = CsrfProtection.of(spec, objectMapper, proxy, timeoutSeconds);
        SessionLogin session = of(spec, applicationBaseUrl, network, objectMapper, proxy, timeoutSeconds, csrf);
        if (session == null) throw new IllegalArgumentException("Application hors mode Session.");
        VirtualUserClients clients = new VirtualUserClients(new VirtualUserCookieJar(), session.network, timeoutSeconds);
        try {
            long startedAt = System.nanoTime();
            Attempt login = session.login(clients.notFollowing(), clients.following(), clients.cookies(), name -> null);
            long loginMs = Duration.ofNanos(System.nanoTime() - startedAt).toMillis();
            if (!login.ok()) return new Verification(login, loginMs, null, false, null, null);

            Integer verificationStatus = null;
            boolean redirected = false;
            String verificationError = null;
            String path = spec.config().verificationPath();
            if (path != null && !path.isBlank()) {
                try {
                    URI uri = URI.create(UrlResolver.resolve(applicationBaseUrl, path));
                    HttpRequest.Builder builder = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(timeoutSeconds)).GET();
                    session.network.applyTo(builder, uri, proxy);
                    HttpResponse<Void> response = clients.following().send(builder.build(), HttpResponse.BodyHandlers.discarding());
                    verificationStatus = response.statusCode();
                    redirected = session.redirectedToLoginPage(null, response);
                } catch (IOException e) {
                    verificationError = NetworkErrors.describe(e, timeoutSeconds);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    verificationError = "vérification interrompue";
                } catch (IllegalArgumentException e) {
                    verificationError = "URL invalide (" + path + ")";
                }
                if (verificationError != null || redirected || verificationStatus < 200 || verificationStatus >= 300) {
                    return new Verification(login, loginMs, verificationStatus, redirected, verificationError, null);
                }
            }
            String csrfError = null;
            if (csrf != null) {
                CsrfProtection.Fetch fetch = csrf.fetch(clients.following(), clients.cookies(), applicationBaseUrl, ResolvedAuth.none(),
                        session.network);
                csrfError = fetch.ok() ? null : fetch.error();
            }
            return new Verification(login, loginMs, verificationStatus, false, null, csrfError);
        } finally {
            clients.shutdownNow();
        }
    }

    /**
     * Reponse d'une etape renvoyee vers la page de connexion : session expiree. Sauf si l'etape attend explicitement un
     * statut 3xx (ex : deconnexion, redirections non suivies).
     */
    boolean redirectedToLoginPage(StepExecutionSpec step, HttpResponse<?> response) {
        Integer expected = step == null ? null : step.expectedStatus();
        if (expected != null && expected >= 300 && expected < 400) return false;
        if (response.previousResponse().isPresent()) return isLoginPage(response.uri());
        int status = response.statusCode();
        return status >= 300 && status < 400 && isLoginPage(location(response));
    }

    /** Meme origine que l'application et meme chemin que la page de connexion (parametres ignores). */
    boolean isLoginPage(URI target) {
        if (target == null || loginPage == null || target.getPath() == null) return false;
        return CsrfProtection.sameOrigin(target.toString(), applicationBaseUrl)
                && normalizedPath(target.getPath()).equals(normalizedPath(loginPage.getPath()));
    }

    private static String normalizedPath(String path) {
        if (path == null || path.isEmpty()) return "/";
        String trimmed = path.replaceAll("/+$", "");
        return trimmed.isEmpty() ? "/" : trimmed;
    }

    /** Cible absolue de l'en-tete Location ; null s'il est absent ou invalide. */
    private static URI location(HttpResponse<?> response) {
        String location = response.headers().firstValue("Location").orElse(null);
        if (location == null || location.isBlank()) return null;
        try {
            return response.uri().resolve(location.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private Attempt fail(Failure failure, String error, Integer status) {
        failures.incrementAndGet();
        return new Attempt(error, failure, status);
    }

    /** Corps de connexion et son Content-Type ; error : variable introuvable ou JSON inutilisable. */
    private record Body(String text, String contentType, String error) {
    }

    private Body body(Function<String, String> lookup) {
        Set<String> missing = new LinkedHashSet<>();
        Function<String, String> resolve = name -> {
            String value = lookup.apply(name.trim());
            if (value == null) missing.add(name.trim());
            return value;
        };
        String template = config.loginBody() == null ? "" : config.loginBody();
        String text;
        String contentType;
        if (config.loginBodyFormat() == LoginBodyFormat.FORM) {
            // Champs du JSON envoyes comme ceux d'un formulaire, valeurs encodees apres remplacement des variables.
            Map<String, Object> fields;
            try {
                fields = objectMapper.readValue(template, new TypeReference<LinkedHashMap<String, Object>>() { });
            } catch (JsonProcessingException e) {
                fields = null;
            }
            if (fields == null) return new Body(null, null, "identifiants de connexion illisibles (objet JSON attendu)");
            List<String> pairs = new ArrayList<>();
            for (Map.Entry<String, Object> field : fields.entrySet()) {
                Object value = field.getValue();
                if (value instanceof Map<?, ?> || value instanceof List<?>) {
                    return new Body(null, null, "champ « " + field.getKey() + " » : valeur simple attendue pour un formulaire");
                }
                String name = RequestBuilder.substitute(field.getKey(), resolve, Function.identity());
                String raw = RequestBuilder.substitute(value == null ? "" : String.valueOf(value), resolve, Function.identity());
                pairs.add(encode(name) + "=" + encode(raw));
            }
            text = String.join("&", pairs);
            contentType = "application/x-www-form-urlencoded";
        } else {
            text = RequestBuilder.substitute(template, resolve, Function.identity());
            contentType = "application/json";
        }
        if (!missing.isEmpty()) {
            List<String> names = missing.stream().map(n -> "${" + n + "}").toList();
            return new Body(null, null, (names.size() == 1 ? "variable " + names.get(0) + " introuvable"
                    : "variables " + String.join(", ", names) + " introuvables")
                    + " dans les identifiants de connexion (ni colonne du CSV, ni variable du scénario)");
        }
        return new Body(text, contentType, null);
    }

    private static String uncapitalize(String text) {
        return text == null || text.isEmpty() ? text : Character.toLowerCase(text.charAt(0)) + text.substring(1);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}

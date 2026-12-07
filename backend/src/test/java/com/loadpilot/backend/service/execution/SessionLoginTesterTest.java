package com.loadpilot.backend.service.execution;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.loadpilot.backend.dto.response.TestRunResponse;
import com.loadpilot.backend.enums.ApplicationAuthType;
import com.loadpilot.backend.enums.CsrfMethods;
import com.loadpilot.backend.enums.CsrfScope;
import com.loadpilot.backend.enums.CsrfTokenSource;
import com.loadpilot.backend.enums.HttpMethod;
import com.loadpilot.backend.service.auth.ApplicationAuthConfig;
import com.loadpilot.backend.service.auth.ApplicationAuthSpec;
import com.loadpilot.backend.service.auth.CsrfSpec;
import com.loadpilot.backend.service.http.NetworkProfile;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Mode Session hors execution : « Tester » un scenario (connexion avec les cookies du test) et test de connexion de l'application. */
class SessionLoginTesterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static HttpServer server;
    private static String baseUrl;
    private static final Set<String> sessions = ConcurrentHashMap.newKeySet();
    /** Session -> jeton CSRF. */
    private static final Map<String, String> csrfTokens = new ConcurrentHashMap<>();

    private final StepTestRunner runner = new StepTestRunner(5, 30, MAPPER);

    @BeforeAll
    static void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", SessionLoginTesterTest::handle);
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        baseUrl = "http://localhost:" + server.getAddress().getPort();
    }

    @AfterAll
    static void stop() {
        server.stop(0);
    }

    private static void handle(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        String cookie = String.valueOf(ex.getRequestHeaders().getFirst("Cookie"));
        String sid = cookie.startsWith("SID=") ? cookie.substring(4) : null;
        boolean open = sid != null && sessions.contains(sid);
        int status = 200;
        switch (path) {
            case "/login" -> {
                if ("GET".equals(ex.getRequestMethod())) break;
                String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                if (body.contains("\"secret\"")) {
                    String created = UUID.randomUUID().toString();
                    sessions.add(created);
                    ex.getResponseHeaders().add("Set-Cookie", "SID=" + created + "; Path=/");
                } else {
                    status = 401;
                }
            }
            case "/account" -> status = open ? 200 : 401;
            // Comme Spring Security : sans session, redirection vers la page de connexion.
            case "/profile" -> {
                if (!open) {
                    ex.getResponseHeaders().add("Location", "/login");
                    status = 302;
                }
            }
            case "/csrf" -> {
                if (open) {
                    String token = "tok-" + UUID.randomUUID();
                    csrfTokens.put(sid, token);
                    ex.getResponseHeaders().add("X-CSRF-Token", token);
                } else {
                    status = 401;
                }
            }
            default -> status = 404;
        }
        ex.sendResponseHeaders(status, -1);
        ex.close();
    }

    private static ApplicationAuthSpec session(String password, String verificationPath) {
        return new ApplicationAuthSpec(ApplicationAuthType.SESSION_LOGIN, new ApplicationAuthConfig(null, null, null, null, null, null,
                "/login", "{\"username\":\"${user}\",\"password\":\"" + password + "\"}", null, null, null, verificationPath, null,
                null, null, null, null));
    }

    private static StepExecutionSpec get(String url) {
        return new StepExecutionSpec(UUID.randomUUID(), url, HttpMethod.GET, url, null, null, null, null, null, null, null, null, null);
    }

    private static TestRunPlan plan(ApplicationAuthSpec auth, StepExecutionSpec... steps) {
        return new TestRunPlan(UUID.randomUUID(), baseUrl, auth, List.of(steps), Map.of("user", "u0"));
    }

    // ---- « Tester » un scenario ----

    @Test
    void tester_logsInWithTheCookiesOfTheTest() {
        TestRunResponse response = runner.run(plan(session("secret", null), get("/account"), get("/account")), StepTestRunner.Listener.NONE);

        assertThat(response.success()).isTrue();
        assertThat(response.auth().success()).isTrue();
        assertThat(response.auth().type()).isEqualTo("SESSION_LOGIN");
        assertThat(response.auth().message()).isEqualTo(
                "Session ouverte : connexion via POST /login (cookies de session renvoyés automatiquement à chaque requête).");
        assertThat(response.steps()).extracting(TestRunResponse.StepResult::status).containsOnly(TestRunResponse.PASSED);
    }

    @Test
    void tester_refusedLogin_skipsTheSteps() {
        TestRunResponse response = runner.run(plan(session("wrong", null), get("/account")), StepTestRunner.Listener.NONE);

        assertThat(response.success()).isFalse();
        assertThat(response.auth().success()).isFalse();
        assertThat(response.auth().message()).isEqualTo(
                "Authentification de l'application échouée : connexion refusée (401) sur /login.");
        assertThat(response.steps()).extracting(TestRunResponse.StepResult::errorKind).containsExactly("AUTH_FAILED");
    }

    @Test
    void tester_stepRedirectedToTheLoginPage_failsAsAnExpiredSession() {
        // La session s'ouvre, mais l'etape envoie un cookie que le serveur ne connait plus (session oubliee).
        sessions.clear();
        StepExecutionSpec forget = new StepExecutionSpec(UUID.randomUUID(), "profile", HttpMethod.GET, "/profile",
                "{\"Cookie\":\"SID=inconnu\"}", null, null, null, null, null, null, null, null);

        TestRunResponse response = runner.run(plan(session("secret", null), forget), StepTestRunner.Listener.NONE);

        TestRunResponse.StepResult step = response.steps().get(0);
        assertThat(step.success()).isFalse();
        assertThat(step.errorKind()).isEqualTo("SESSION_EXPIRED");
        assertThat(step.error()).isEqualTo("Session expirée : redirection vers la page de connexion.");
        assertThat(step.response().status()).isEqualTo(200);
    }

    // ---- Test de connexion de l'application ----

    private static SessionLogin.Verification verify(ApplicationAuthSpec spec) {
        return SessionLogin.verify(spec, baseUrl, NetworkProfile.inherit(), MAPPER, 5);
    }

    @Test
    void connectionTest_logsIn_thenChecksTheVerificationEndpointWithTheSessionCookies() {
        // Identifiants fixes : le test de connexion n'a pas les variables d'un scenario.
        SessionLogin.Verification v = verify(new ApplicationAuthSpec(ApplicationAuthType.SESSION_LOGIN, new ApplicationAuthConfig(null,
                null, null, null, null, null, "/login", "{\"password\":\"secret\"}", null, null, null, "/account", null, null, null, null,
                null)));

        assertThat(v.login().ok()).isTrue();
        assertThat(v.verificationStatus()).isEqualTo(200);
        assertThat(v.verificationRedirectedToLogin()).isFalse();
        assertThat(v.csrfError()).isNull();
    }

    @Test
    void connectionTest_withoutVariables_cannotResolveCsvCredentials() {
        SessionLogin.Verification v = verify(session("secret", null));

        assertThat(v.login().failure()).isEqualTo(SessionLogin.Failure.CONFIGURATION);
        assertThat(v.login().error()).startsWith("variable ${user} introuvable");
    }

    @Test
    void connectionTest_verificationRedirectedToTheLoginPage_isReported() {
        ApplicationAuthSpec spec = new ApplicationAuthSpec(ApplicationAuthType.SESSION_LOGIN, new ApplicationAuthConfig(null, null, null,
                null, null, null, "/login", "{\"password\":\"secret\"}", null, null, null, "/profile", null, null, null, null, null));
        // /profile redirige toujours ici : la session est ouverte mais son cookie n'est pas celui attendu par /profile.
        sessions.clear();
        server.removeContext("/");
        server.createContext("/", ex -> {
            if (ex.getRequestURI().getPath().equals("/profile")) {
                ex.getResponseHeaders().add("Location", "/login");
                ex.sendResponseHeaders(302, -1);
                ex.close();
            } else {
                handle(ex);
            }
        });
        try {
            SessionLogin.Verification v = verify(spec);

            assertThat(v.login().ok()).isTrue();
            assertThat(v.verificationRedirectedToLogin()).isTrue();
        } finally {
            server.removeContext("/");
            server.createContext("/", SessionLoginTesterTest::handle);
        }
    }

    @Test
    void connectionTest_fetchesTheCsrfTokenWithTheSessionCookies() {
        ApplicationAuthSpec spec = new ApplicationAuthSpec(ApplicationAuthType.SESSION_LOGIN, new ApplicationAuthConfig(null, null, null,
                null, null, null, "/login", "{\"password\":\"secret\"}", null, null, null, null, null, null, null, null, null))
                .withCsrf(new CsrfSpec("/csrf", CsrfTokenSource.HEADER, "X-CSRF-Token", "X-CSRF-Token", CsrfMethods.WRITES,
                        CsrfScope.VIRTUAL_USER));

        SessionLogin.Verification v = verify(spec);

        // /csrf repond 401 sans la session : le jeton n'est obtenu qu'avec les cookies de la connexion.
        assertThat(v.login().ok()).isTrue();
        assertThat(v.csrfError()).isNull();
    }
}

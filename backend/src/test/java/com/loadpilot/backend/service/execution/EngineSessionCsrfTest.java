package com.loadpilot.backend.service.execution;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.loadpilot.backend.enums.ApplicationAuthType;
import com.loadpilot.backend.enums.CsrfMethods;
import com.loadpilot.backend.enums.CsrfScope;
import com.loadpilot.backend.enums.CsrfTokenSource;
import com.loadpilot.backend.enums.CsvDistribution;
import com.loadpilot.backend.enums.ExecutionStatus;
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
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Mode Session avec protection CSRF, comme Spring Security : jeton lie a la session (anonyme avant la connexion), exige
 * par la connexion et par les ecritures, change a la connexion. Jeton recupere avant la connexion avec les cookies du VU,
 * jamais reutilise ensuite ; recupere de nouveau apres une reconnexion ; echecs expliques.
 */
class EngineSessionCsrfTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ExecutorService EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();
    private static HttpServer server;
    private static String baseUrl;

    /** Session (anonyme ou connectee) -> jeton CSRF en vigueur. */
    private static final Map<String, String> tokens = new ConcurrentHashMap<>();
    /** Sessions connectees -> utilisateur. */
    private static final Map<String, String> users = new ConcurrentHashMap<>();
    private static final AtomicInteger loginRequests = new AtomicInteger();
    /** La connexion refuse tout (403), jeton ou non. */
    private static volatile boolean loginAlwaysForbidden;

    private final HttpClientExecutionEngine engine = new HttpClientExecutionEngine(5, MAPPER, EXECUTOR);

    @BeforeAll
    static void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 1024);
        server.createContext("/", EngineSessionCsrfTest::handle);
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        baseUrl = "http://localhost:" + server.getAddress().getPort();
        new HttpClientExecutionEngine(2, MAPPER, EXECUTOR).warmUpHttpClient();
    }

    @AfterAll
    static void stop() {
        server.stop(0);
        EXECUTOR.shutdown();
    }

    @BeforeEach
    void reset() {
        tokens.clear();
        users.clear();
        loginRequests.set(0);
        loginAlwaysForbidden = false;
    }

    private static void handle(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        String sid = cookie(ex, "SID");
        String sent = ex.getRequestHeaders().getFirst("X-CSRF-TOKEN");
        boolean tokenOk = sid != null && sent != null && sent.equals(tokens.get(sid));
        int status = 200;
        switch (path) {
            // Jeton de la session ; sans session, une session anonyme est ouverte (cookie SID).
            case "/csrf" -> {
                if (sid == null || !tokens.containsKey(sid)) {
                    sid = UUID.randomUUID().toString();
                    ex.getResponseHeaders().add("Set-Cookie", "SID=" + sid + "; Path=/; HttpOnly");
                }
                String token = UUID.randomUUID().toString();
                tokens.put(sid, token);
                ex.getResponseHeaders().add("X-CSRF-TOKEN", token);
            }
            // Jeton reserve aux utilisateurs connectes.
            case "/csrf-connected" -> status = sid != null && users.containsKey(sid) ? 200 : 401;
            // Connexion par formulaire : jeton de la session anonyme exige ; session et jeton changes ensuite.
            case "/login" -> {
                loginRequests.incrementAndGet();
                String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                if (loginAlwaysForbidden || !tokenOk) {
                    status = 403;
                } else if (!body.contains("password=secret")) {
                    ex.getResponseHeaders().add("Location", "/login?error");
                    status = 302;
                } else {
                    tokens.remove(sid);
                    String created = UUID.randomUUID().toString();
                    users.put(created, "agent");
                    tokens.put(created, UUID.randomUUID().toString());
                    ex.getResponseHeaders().add("Set-Cookie", "SID=" + created + "; Path=/; HttpOnly");
                    ex.getResponseHeaders().add("Location", "/");
                    status = 302;
                }
            }
            // Ecriture : session connectee et jeton de cette session.
            case "/transfer" -> status = sid == null || !users.containsKey(sid) ? 401 : tokenOk ? 200 : 403;
            case "/expire" -> {
                users.clear();
                tokens.clear();
            }
            default -> status = 404;
        }
        ex.sendResponseHeaders(status, -1);
        ex.close();
    }

    private static String cookie(HttpExchange ex, String name) {
        String header = ex.getRequestHeaders().getFirst("Cookie");
        if (header == null) return null;
        for (String pair : header.split(";")) {
            String[] parts = pair.trim().split("=", 2);
            if (parts.length == 2 && parts[0].equals(name)) return parts[1];
        }
        return null;
    }

    private static ApplicationAuthSpec session(String password, String fetchPath, boolean login) {
        return new ApplicationAuthSpec(ApplicationAuthType.SESSION_LOGIN, new ApplicationAuthConfig(null, null, null, null, null, null,
                "/login", "{\"username\":\"${user}\",\"password\":\"" + password + "\"}", null, null, null, null, null,
                com.loadpilot.backend.enums.LoginBodyFormat.FORM, null, null, null))
                .withCsrf(new CsrfSpec(fetchPath, CsrfTokenSource.HEADER, "X-CSRF-TOKEN", "X-CSRF-TOKEN", CsrfMethods.WRITES,
                        CsrfScope.VIRTUAL_USER, login));
    }

    private static StepExecutionSpec step(HttpMethod method, String url) {
        return new StepExecutionSpec(UUID.randomUUID(), url, method, url, null, null, null, null, null, null, null, null, null);
    }

    private ScenarioExecutionOutcome run(ApplicationAuthSpec auth, List<StepExecutionSpec> steps, int vus, int iterations) {
        List<Map<String, String>> rows = IntStream.range(0, vus).mapToObj(i -> Map.of("user", "u" + i)).toList();
        return engine.execute(steps, baseUrl, auth, new LoadTestSpec(vus, 0, null, iterations, 0, null),
                new RunningExecutionHandle(), new VariableSources(rows, CsvDistribution.PER_VIRTUAL_USER, Map.of(), steps));
    }

    @Test
    void protectedLogin_tokenFetchedWithTheCookiesOfTheVirtualUser_thenANewTokenForTheWrites() {
        ScenarioExecutionOutcome outcome = run(session("secret", "/csrf", true), List.of(step(HttpMethod.POST, "/transfer")), 3, 2);

        assertThat(outcome.finalStatus()).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(outcome.stepOutcomes()).hasSize(6).allSatisfy(o -> assertThat(o.httpStatus()).isEqualTo(200));
        assertThat(outcome.session()).isEqualTo(new SessionLogin.Counters(4, 0, 0));
        // Avant chaque connexion (essai + 3 VU), puis un jeton par iteration pour les ecritures (3 x 2) : jamais celui de la connexion.
        assertThat(outcome.csrf()).isEqualTo(new CsrfProtection.Counters(10, 0, 0));
    }

    @Test
    void loginProtected_butOptionOff_isRefused403() {
        ScenarioExecutionOutcome outcome = run(session("secret", "/csrf", false), List.of(step(HttpMethod.POST, "/transfer")), 1, 1);

        assertThat(outcome.finalStatus()).isEqualTo(ExecutionStatus.FAILED);
        assertThat(outcome.errorMessage()).isEqualTo("Authentification : connexion refusée (403) sur /login");
        assertThat(outcome.csrf()).isEqualTo(new CsrfProtection.Counters(0, 0, 0));
    }

    @Test
    void tokenNotObtainedBeforeTheLogin_noLoginSent_explained() {
        ScenarioExecutionOutcome outcome = run(session("secret", "/csrf-connected", true), List.of(step(HttpMethod.POST, "/transfer")), 1, 1);

        assertThat(outcome.errorMessage()).isEqualTo("Authentification : jeton CSRF de la connexion non obtenu "
                + "(jeton CSRF : GET /csrf-connected a répondu HTTP 401 (attendu 2xx))");
        assertThat(loginRequests.get()).isZero();
        assertThat(outcome.session()).isEqualTo(new SessionLogin.Counters(0, 1, 0));
        assertThat(outcome.csrf()).isEqualTo(new CsrfProtection.Counters(1, 1, 0));
    }

    @Test
    void loginForbiddenDespiteTheToken_saysSo() {
        loginAlwaysForbidden = true;

        ScenarioExecutionOutcome outcome = run(session("secret", "/csrf", true), List.of(step(HttpMethod.POST, "/transfer")), 1, 1);

        assertThat(outcome.errorMessage()).isEqualTo("Authentification : connexion refusée (403) sur /login, malgré le jeton CSRF envoyé");
    }

    @Test
    void wrongPassword_withTheToken_isARedirectionToTheLoginPage() {
        ScenarioExecutionOutcome outcome = run(session("wrong", "/csrf", true), List.of(step(HttpMethod.POST, "/transfer")), 1, 1);

        assertThat(outcome.errorMessage()).isEqualTo(
                "Authentification : connexion refusée : redirection vers la page de connexion /login (identifiants refusés ?)");
    }

    @Test
    void expiredSession_reconnects_withANewLoginToken_thenANewTokenForTheWrites() {
        List<StepExecutionSpec> steps = List.of(step(HttpMethod.POST, "/transfer"), step(HttpMethod.GET, "/expire"),
                step(HttpMethod.POST, "/transfer"));

        ScenarioExecutionOutcome outcome = run(session("secret", "/csrf", true), steps, 1, 1);

        assertThat(outcome.finalStatus()).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(outcome.stepOutcomes()).extracting(StepOutcome::httpStatus).containsExactly(200, 200, 200);
        assertThat(outcome.session()).isEqualTo(new SessionLogin.Counters(3, 0, 1));
        // Connexions (essai, VU, reconnexion) et ecritures avant et apres la reconnexion.
        assertThat(outcome.csrf()).isEqualTo(new CsrfProtection.Counters(5, 0, 0));
    }

    @Test
    void tester_andConnectionTest_sendTheTokenWithTheLogin() {
        TestRunResponseAssert.passes(new StepTestRunner(5, 30, MAPPER).run(new TestRunPlan(UUID.randomUUID(), baseUrl,
                session("secret", "/csrf", true), List.of(step(HttpMethod.POST, "/transfer")), Map.of("user", "u0")), StepTestRunner.Listener.NONE));

        ApplicationAuthSpec fixed = new ApplicationAuthSpec(ApplicationAuthType.SESSION_LOGIN, new ApplicationAuthConfig(null, null, null,
                null, null, null, "/login", "{\"password\":\"secret\"}", null, null, null, null, null,
                com.loadpilot.backend.enums.LoginBodyFormat.FORM, null, null, null))
                .withCsrf(new CsrfSpec("/csrf", CsrfTokenSource.HEADER, "X-CSRF-TOKEN", "X-CSRF-TOKEN", CsrfMethods.WRITES,
                        CsrfScope.VIRTUAL_USER, true));
        SessionLogin.Verification v = SessionLogin.verify(fixed, baseUrl, NetworkProfile.inherit(), MAPPER, 5);
        assertThat(v.login().ok()).isTrue();
        assertThat(v.csrfError()).isNull();
    }

    /** Test detaille reussi, avec le detail de l'echec sinon. */
    private static final class TestRunResponseAssert {
        static void passes(com.loadpilot.backend.dto.response.TestRunResponse response) {
            assertThat(response.auth().message()).startsWith("Session ouverte");
            assertThat(response.steps()).allSatisfy(s -> assertThat(s.success()).as(s.error()).isTrue());
        }
    }
}

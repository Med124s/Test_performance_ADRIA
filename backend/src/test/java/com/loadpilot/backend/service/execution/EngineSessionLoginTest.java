package com.loadpilot.backend.service.execution;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.loadpilot.backend.enums.ApplicationAuthType;
import com.loadpilot.backend.enums.CsvDistribution;
import com.loadpilot.backend.enums.ExecutionStatus;
import com.loadpilot.backend.enums.HttpMethod;
import com.loadpilot.backend.enums.LoginBodyFormat;
import com.loadpilot.backend.service.auth.ApplicationAuthConfig;
import com.loadpilot.backend.service.auth.ApplicationAuthSpec;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Mode Session : connexion propre a chaque utilisateur virtuel (son pot de cookies), connexion d'essai, session gardee
 * d'une iteration a l'autre ou rouverte a chaque iteration, reconnexion apres un 401 ou une redirection vers la page de
 * connexion, corps JSON ou formulaire, cookie de session attendu, connexions hors resultats et comptees a part.
 */
class EngineSessionLoginTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ExecutorService EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();
    private static HttpServer server;
    private static String baseUrl;

    /** Session -> utilisateur connecte. */
    private static final Map<String, String> sessions = new ConcurrentHashMap<>();
    private static final AtomicInteger nextSession = new AtomicInteger();
    private static final AtomicInteger loginRequests = new AtomicInteger();
    /** Numeros (1 = connexion d'essai) des connexions refusees par 503. */
    private static final List<Integer> refusedLogins = Collections.synchronizedList(new ArrayList<>());
    private static final List<String> loginContentTypes = Collections.synchronizedList(new ArrayList<>());
    private static final List<String> loginBodies = Collections.synchronizedList(new ArrayList<>());
    private static final List<Long> loginTimes = Collections.synchronizedList(new ArrayList<>());
    /** Session absente : redirection vers /login (comme Spring Security) plutot que 401. */
    private static volatile boolean redirectWhenAnonymous;

    private final HttpClientExecutionEngine engine = new HttpClientExecutionEngine(5, MAPPER, EXECUTOR);

    @BeforeAll
    static void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 1024);
        server.createContext("/", EngineSessionLoginTest::handle);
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
        sessions.clear();
        loginRequests.set(0);
        refusedLogins.clear();
        loginContentTypes.clear();
        loginBodies.clear();
        loginTimes.clear();
        redirectWhenAnonymous = false;
    }

    private static void handle(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        String method = ex.getRequestMethod();
        String sid = cookie(ex, "SID");
        String user = sid == null ? null : sessions.get(sid);
        int status = 200;
        switch (path) {
            case "/login" -> {
                if ("GET".equals(method)) break; // page de connexion
                int number = loginRequests.incrementAndGet();
                loginTimes.add(System.nanoTime());
                String contentType = ex.getRequestHeaders().getFirst("Content-Type");
                String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                loginContentTypes.add(contentType);
                loginBodies.add(body);
                boolean form = contentType != null && contentType.startsWith("application/x-www-form-urlencoded");
                Map<String, String> fields = form ? formFields(body) : jsonFields(body);
                if (refusedLogins.contains(number)) {
                    status = 503;
                } else if (!"secret".equals(fields.get("password"))) {
                    if (form) {
                        ex.getResponseHeaders().add("Location", "/login?error");
                        status = 302;
                    } else {
                        status = 401;
                    }
                } else {
                    String created = "s" + nextSession.incrementAndGet();
                    sessions.put(created, fields.get("username"));
                    ex.getResponseHeaders().add("Set-Cookie", "SID=" + created + "; Path=/; HttpOnly");
                    if (form) {
                        ex.getResponseHeaders().add("Location", "/home");
                        status = 302;
                    }
                }
            }
            // Page protegee : exige une session, et celle de l'utilisateur annonce par X-User s'il est indique.
            case "/account" -> {
                String expected = ex.getRequestHeaders().getFirst("X-User");
                if (user == null) {
                    status = anonymous(ex);
                } else if (expected != null && !expected.equals(user)) {
                    status = 409;
                }
            }
            // Toutes les sessions expirent.
            case "/expire" -> sessions.clear();
            // L'application change l'identifiant de session (l'ancien n'est plus valable).
            case "/rotate" -> {
                if (user == null) {
                    status = anonymous(ex);
                } else {
                    sessions.remove(sid);
                    String rotated = "s" + nextSession.incrementAndGet();
                    sessions.put(rotated, user);
                    ex.getResponseHeaders().add("Set-Cookie", "SID=" + rotated + "; Path=/; HttpOnly");
                }
            }
            case "/extra" -> ex.getResponseHeaders().add("Set-Cookie", "EXTRA=1; Path=/");
            case "/check-extra" -> status = cookie(ex, "EXTRA") == null ? 200 : 409;
            case "/logout" -> {
                if (sid != null) sessions.remove(sid);
                ex.getResponseHeaders().add("Location", "/login?logout");
                status = 302;
            }
            // Renvoie toujours vers la page de connexion, session ou non.
            case "/bounce" -> {
                ex.getResponseHeaders().add("Location", "/login");
                status = 302;
            }
            case "/home" -> { }
            default -> status = 404;
        }
        ex.sendResponseHeaders(status, -1);
        ex.close();
    }

    private static int anonymous(HttpExchange ex) {
        if (!redirectWhenAnonymous) return 401;
        ex.getResponseHeaders().add("Location", "/login");
        return 302;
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

    private static Map<String, String> formFields(String body) {
        Map<String, String> fields = new HashMap<>();
        for (String pair : body.split("&")) {
            String[] parts = pair.split("=", 2);
            if (parts.length == 2) {
                fields.put(URLDecoder.decode(parts[0], StandardCharsets.UTF_8), URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
            }
        }
        return fields;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> jsonFields(String body) {
        try {
            return MAPPER.readValue(body, Map.class);
        } catch (IOException e) {
            return Map.of();
        }
    }

    // ---- Construction ----

    private static final String JSON_BODY = "{\"username\":\"${user}\",\"password\":\"secret\"}";

    private static ApplicationAuthSpec session(String body, LoginBodyFormat format, String cookieName, Boolean relogin) {
        return new ApplicationAuthSpec(ApplicationAuthType.SESSION_LOGIN, new ApplicationAuthConfig(null, null, null, null, null, null,
                "/login", body, null, null, null, null, null, format, cookieName, null, relogin));
    }

    private static ApplicationAuthSpec session() {
        return session(JSON_BODY, null, null, null);
    }

    private static StepExecutionSpec get(String name, String url, String headers) {
        return new StepExecutionSpec(UUID.randomUUID(), name, HttpMethod.GET, url, headers, null, null, null, null, null, null,
                null, null);
    }

    private static StepExecutionSpec account() {
        return get("account", "/account", "{\"X-User\":\"${user}\"}");
    }

    private static List<Map<String, String>> users(int count) {
        return IntStream.range(0, count).mapToObj(i -> Map.of("user", "u" + i)).toList();
    }

    private ScenarioExecutionOutcome run(ApplicationAuthSpec auth, List<StepExecutionSpec> steps, int vus, int iterations) {
        return run(engine, auth, steps, vus, iterations, users(vus));
    }

    private static ScenarioExecutionOutcome run(HttpClientExecutionEngine engine, ApplicationAuthSpec auth, List<StepExecutionSpec> steps,
            int vus, int iterations, List<Map<String, String>> rows) {
        return engine.execute(steps, baseUrl, auth, new LoadTestSpec(vus, 0, null, iterations, 0, null),
                new RunningExecutionHandle(), new VariableSources(rows, CsvDistribution.PER_VIRTUAL_USER, Map.of(), steps));
    }

    // ---- Session par utilisateur virtuel ----

    @Test
    void eachVirtualUser_logsInOnce_andKeepsItsSessionAcrossIterations() {
        ScenarioExecutionOutcome outcome = run(session(), List.of(account()), 3, 3);

        assertThat(outcome.finalStatus()).isEqualTo(ExecutionStatus.SUCCESS);
        // Connexions hors resultats : seules les 9 requetes du scenario sont comptees.
        assertThat(outcome.stepOutcomes()).hasSize(9).allSatisfy(o -> assertThat(o.httpStatus()).isEqualTo(200));
        // Connexion d'essai + une par VU.
        assertThat(loginRequests.get()).isEqualTo(4);
        assertThat(outcome.session()).isEqualTo(new SessionLogin.Counters(4, 0, 0));
        assertThat(outcome.csrf()).isNull();
    }

    @Test
    void virtualUsers_neverShareTheirSessions() {
        // /account renvoie 409 si la session recue n'est pas celle de l'utilisateur du VU (ligne CSV du VU).
        ScenarioExecutionOutcome outcome = run(session(), List.of(account(), account()), 25, 2);

        assertThat(outcome.stepOutcomes()).hasSize(100).allSatisfy(o -> assertThat(o.httpStatus()).isEqualTo(200));
        assertThat(outcome.session().logins()).isEqualTo(26);
    }

    @Test
    void reloginOption_opensANewSessionAtEachIteration() {
        ScenarioExecutionOutcome outcome = run(session(JSON_BODY, null, null, true), List.of(account()), 2, 3);

        assertThat(outcome.finalStatus()).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(outcome.session()).isEqualTo(new SessionLogin.Counters(7, 0, 0));
    }

    @Test
    void sessionCookieChangedByTheApplication_isKept_whileOtherCookiesAreForgottenAtEachIteration() {
        // Iteration suivante : EXTRA oublie (/check-extra 200), SID tourne garde (sinon 401 et reconnexion).
        List<StepExecutionSpec> steps = List.of(get("check", "/check-extra", null), account(), get("rotate", "/rotate", null),
                get("extra", "/extra", null), account());

        ScenarioExecutionOutcome outcome = run(session(), steps, 1, 3);

        assertThat(outcome.stepOutcomes()).hasSize(15).allSatisfy(o -> assertThat(o.httpStatus()).isEqualTo(200));
        assertThat(outcome.session()).isEqualTo(new SessionLogin.Counters(2, 0, 0));
    }

    // ---- Expiration ----

    @Test
    void expiredSession_401_reconnectsTheVirtualUser_andReplaysTheStep() {
        ScenarioExecutionOutcome outcome = run(session(), List.of(account(), get("expire", "/expire", null), account()), 1, 1);

        assertThat(outcome.finalStatus()).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(outcome.stepOutcomes()).extracting(StepOutcome::httpStatus).containsExactly(200, 200, 200);
        assertThat(outcome.session()).isEqualTo(new SessionLogin.Counters(3, 0, 1));
    }

    @Test
    void redirectionToTheLoginPage_isAnExpiry_evenWhenTheLoginPageAnswers200() {
        redirectWhenAnonymous = true;

        ScenarioExecutionOutcome outcome = run(session(), List.of(account(), get("expire", "/expire", null), account()), 1, 1);

        assertThat(outcome.finalStatus()).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(outcome.stepOutcomes()).extracting(StepOutcome::httpStatus).containsExactly(200, 200, 200);
        assertThat(outcome.session().renewals()).isEqualTo(1);
    }

    @Test
    void stepStillRedirectedToTheLoginPage_afterReconnection_fails() {
        ScenarioExecutionOutcome outcome = run(session(), List.of(get("bounce", "/bounce", null)), 1, 1);

        StepOutcome bounced = outcome.stepOutcomes().get(0);
        assertThat(bounced.success()).isFalse();
        assertThat(bounced.httpStatus()).isEqualTo(200);
        assertThat(bounced.error()).isEqualTo(HttpClientExecutionEngine.SESSION_EXPIRED_MESSAGE);
        assertThat(outcome.session()).isEqualTo(new SessionLogin.Counters(3, 0, 1));
    }

    @Test
    void logoutStep_expectingA302_isNotAnExpiry() {
        redirectWhenAnonymous = true;
        StepExecutionSpec logout = new StepExecutionSpec(UUID.randomUUID(), "logout", HttpMethod.POST, "/logout", null, null, 302, null,
                null, false, null, null, null);

        ScenarioExecutionOutcome outcome = run(session(), List.of(account(), logout), 1, 1);

        assertThat(outcome.finalStatus()).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(outcome.stepOutcomes()).extracting(StepOutcome::httpStatus).containsExactly(200, 302);
        assertThat(outcome.session().renewals()).isZero();
    }

    @Test
    void stepToAnotherOrigin_answering401_doesNotReconnect() {
        StepExecutionSpec elsewhere = get("elsewhere", "http://127.0.0.1:" + server.getAddress().getPort() + "/account", null);

        ScenarioExecutionOutcome outcome = run(session(), List.of(elsewhere), 1, 1);

        // Cookie de session non envoye a une autre origine : 401, sans reconnexion.
        assertThat(outcome.stepOutcomes()).extracting(StepOutcome::httpStatus).containsExactly(401);
        assertThat(outcome.session().renewals()).isZero();
        assertThat(outcome.session().logins()).isEqualTo(2);
    }

    // ---- Connexion ----

    @Test
    void refusedProbe_failsTheExecution_beforeAnyStep() {
        ScenarioExecutionOutcome outcome = run(session("{\"username\":\"${user}\",\"password\":\"wrong\"}", null, null, null),
                List.of(account()), 3, 1);

        assertThat(outcome.finalStatus()).isEqualTo(ExecutionStatus.FAILED);
        assertThat(outcome.errorMessage()).isEqualTo("Authentification : connexion refusée (401) sur /login");
        assertThat(outcome.stepOutcomes()).isEmpty();
        assertThat(outcome.session()).isEqualTo(new SessionLogin.Counters(1, 1, 0));
        assertThat(loginRequests.get()).isEqualTo(1);
    }

    @Test
    void formLogin_sendsUrlEncodedFields_andAcceptsTheRedirectionAway() {
        ScenarioExecutionOutcome outcome = run(session("{\"username\":\"${user}\",\"password\":\"s&cret=\"}", LoginBodyFormat.FORM,
                null, null), List.of(account()), 1, 1);

        // Mot de passe faux : 302 vers /login?error, connexion refusee.
        assertThat(outcome.errorMessage()).isEqualTo(
                "Authentification : connexion refusée : redirection vers la page de connexion /login (identifiants refusés ?)");
        assertThat(loginContentTypes).containsExactly("application/x-www-form-urlencoded");
        assertThat(loginBodies).containsExactly("username=u0&password=s%26cret%3D");

        reset();
        outcome = run(session("{\"username\":\"${user}\",\"password\":\"secret\"}", LoginBodyFormat.FORM, null, null),
                List.of(account()), 2, 2);

        assertThat(outcome.finalStatus()).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(outcome.session()).isEqualTo(new SessionLogin.Counters(3, 0, 0));
    }

    @Test
    void jsonLogin_replacesTheVariablesOfTheVirtualUser() {
        run(session(), List.of(account()), 2, 1);

        assertThat(loginContentTypes).containsOnly("application/json");
        assertThat(loginBodies).containsExactlyInAnyOrder(
                "{\"username\":\"u0\",\"password\":\"secret\"}",
                "{\"username\":\"u0\",\"password\":\"secret\"}",
                "{\"username\":\"u1\",\"password\":\"secret\"}");
    }

    @Test
    void missingSessionCookie_failsTheLogin() {
        ScenarioExecutionOutcome outcome = run(session(JSON_BODY, null, "JSESSIONID", null), List.of(account()), 1, 1);

        assertThat(outcome.finalStatus()).isEqualTo(ExecutionStatus.FAILED);
        assertThat(outcome.errorMessage()).isEqualTo("Authentification : cookie de session « JSESSIONID » non posé par la connexion (HTTP 200)");

        reset();
        assertThat(run(session(JSON_BODY, null, "SID", null), List.of(account()), 1, 1).finalStatus()).isEqualTo(ExecutionStatus.SUCCESS);
    }

    @Test
    void missingVariable_failsTheProbe_withoutSendingIt() {
        ScenarioExecutionOutcome outcome = run(engine, session(), List.of(account()), 1, 1, List.of());

        assertThat(outcome.errorMessage()).isEqualTo("Authentification : variable ${user} introuvable dans les identifiants de connexion "
                + "(ni colonne du CSV, ni variable du scénario)");
        assertThat(outcome.session()).isEqualTo(new SessionLogin.Counters(0, 1, 0));
        assertThat(loginRequests.get()).isZero();
    }

    @Test
    void loginRefusedDuringTheTest_failsTheStep_andIsRetriedAtTheNextIterationAfterThePause() {
        HttpClientExecutionEngine quick = new HttpClientExecutionEngine(5, MAPPER, EXECUTOR);
        quick.sessionRetryCooldownNanos = TimeUnit.MILLISECONDS.toNanos(400);
        refusedLogins.add(2); // connexion du VU (la 1re est la connexion d'essai)

        ScenarioExecutionOutcome outcome = run(quick, session(), List.of(account(), account()), 1, 2, users(1));

        // Iteration 0 : etape en echec, sans requete ; iteration 1 : nouvelle connexion apres la pause, puis succes.
        assertThat(outcome.stepOutcomes()).hasSize(3);
        StepOutcome refused = outcome.stepOutcomes().get(0);
        assertThat(refused.success()).isFalse();
        assertThat(refused.httpStatus()).isNull();
        assertThat(refused.error()).isEqualTo("Connexion de l'utilisateur virtuel impossible : connexion refusée (503) sur /login");
        assertThat(outcome.stepOutcomes().subList(1, 3)).allSatisfy(o -> assertThat(o.httpStatus()).isEqualTo(200));
        assertThat(outcome.session()).isEqualTo(new SessionLogin.Counters(3, 1, 0));
        assertThat(TimeUnit.NANOSECONDS.toMillis(loginTimes.get(2) - loginTimes.get(1))).isGreaterThanOrEqualTo(390);
    }

    @Test
    void reconnectionRefused_afterAnExpiry_failsTheStep() {
        refusedLogins.add(3); // probe, connexion du VU, puis reconnexion refusee

        ScenarioExecutionOutcome outcome = run(session(), List.of(account(), get("expire", "/expire", null), account()), 1, 1);

        assertThat(outcome.stepOutcomes()).extracting(StepOutcome::httpStatus).containsExactly(200, 200, 401);
        assertThat(outcome.stepOutcomes().get(2).error())
                .isEqualTo("Reponse HTTP 401 (attendu 2xx-3xx) ; session expirée, reconnexion impossible : connexion refusée (503) sur /login");
        assertThat(outcome.session()).isEqualTo(new SessionLogin.Counters(3, 1, 0));
    }

    @Test
    void otherModes_haveNoSessionCounters() {
        ScenarioExecutionOutcome outcome = run(ApplicationAuthSpec.none(), List.of(get("home", "/home", null)), 1, 1);

        assertThat(outcome.session()).isNull();
        assertThat(loginRequests.get()).isZero();
    }
}

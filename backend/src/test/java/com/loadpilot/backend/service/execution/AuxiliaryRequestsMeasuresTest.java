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
import com.loadpilot.backend.enums.LoginBodyFormat;
import com.loadpilot.backend.service.auth.ApplicationAuthConfig;
import com.loadpilot.backend.service.auth.ApplicationAuthSpec;
import com.loadpilot.backend.service.auth.CsrfSpec;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Requetes annexes comptees par seconde, a part des requetes metier (D15), contre un vrai serveur HTTP local : connexions
 * Session et jetons CSRF, demandes du jeton de l'application, nouveaux essais apres un 401, requetes coupees par
 * l'annulation ; compteurs existants inchanges.
 */
class AuxiliaryRequestsMeasuresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ExecutorService EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();

    private final HttpClientExecutionEngine engine = new HttpClientExecutionEngine(5, MAPPER, EXECUTOR);
    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    private String start(HttpHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 1024);
        server.createContext("/", handler);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        return "http://localhost:" + server.getAddress().getPort();
    }

    private static void respond(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) ex.getResponseBody().write(bytes);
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

    private static StepExecutionSpec step(HttpMethod method, String url) {
        return new StepExecutionSpec(UUID.randomUUID(), url, method, url, null, null, null, null, null, null, null, null, null);
    }

    private static LiveStats.Measures measures(RunningExecutionHandle handle) {
        return handle.liveStats().window(0, LiveStats.MAX_WINDOW_SECONDS).measures();
    }

    // ------------------------------------------------------------------ Session + CSRF a la connexion

    /** Comme Spring Security : jeton de la session (anonyme avant la connexion), exige par la connexion et les ecritures. */
    private HttpHandler sessionServer() {
        Map<String, String> tokens = new ConcurrentHashMap<>();
        Map<String, String> users = new ConcurrentHashMap<>();
        return ex -> {
            String sid = cookie(ex, "SID");
            String sent = ex.getRequestHeaders().getFirst("X-CSRF-TOKEN");
            boolean tokenOk = sid != null && sent != null && sent.equals(tokens.get(sid));
            switch (ex.getRequestURI().getPath()) {
                case "/csrf" -> {
                    if (sid == null || !tokens.containsKey(sid)) {
                        sid = UUID.randomUUID().toString();
                        ex.getResponseHeaders().add("Set-Cookie", "SID=" + sid + "; Path=/; HttpOnly");
                    }
                    String token = UUID.randomUUID().toString();
                    tokens.put(sid, token);
                    ex.getResponseHeaders().add("X-CSRF-TOKEN", token);
                    respond(ex, 200, "");
                }
                case "/login" -> {
                    ex.getRequestBody().readAllBytes();
                    if (!tokenOk) {
                        respond(ex, 403, "");
                        return;
                    }
                    tokens.remove(sid);
                    String created = UUID.randomUUID().toString();
                    users.put(created, "agent");
                    tokens.put(created, UUID.randomUUID().toString());
                    ex.getResponseHeaders().add("Set-Cookie", "SID=" + created + "; Path=/; HttpOnly");
                    ex.getResponseHeaders().add("Location", "/");
                    respond(ex, 302, "");
                }
                case "/transfer" -> respond(ex, sid == null || !users.containsKey(sid) ? 401 : tokenOk ? 200 : 403, "");
                default -> respond(ex, 404, "");
            }
        };
    }

    private static ApplicationAuthSpec sessionWithCsrfLogin() {
        return new ApplicationAuthSpec(ApplicationAuthType.SESSION_LOGIN, new ApplicationAuthConfig(null, null, null, null, null, null,
                "/login", "{\"username\":\"${user}\",\"password\":\"secret\"}", null, null, null, null, null,
                LoginBodyFormat.FORM, null, null, null))
                .withCsrf(new CsrfSpec("/csrf", CsrfTokenSource.HEADER, "X-CSRF-TOKEN", "X-CSRF-TOKEN", CsrfMethods.WRITES,
                        CsrfScope.VIRTUAL_USER, true));
    }

    @Test
    void sessionLoginsAndCsrfTokens_countedPerKind_apartFromTheBusinessRequests() throws IOException {
        String base = start(sessionServer());
        List<StepExecutionSpec> steps = List.of(step(HttpMethod.POST, "/transfer"));
        List<Map<String, String>> rows = IntStream.range(0, 3).mapToObj(i -> Map.of("user", "u" + i)).toList();
        RunningExecutionHandle handle = new RunningExecutionHandle();

        ScenarioExecutionOutcome outcome = engine.execute(steps, base, sessionWithCsrfLogin(), new LoadTestSpec(3, 0, null, 2, 0, null),
                handle, new VariableSources(rows, CsvDistribution.PER_VIRTUAL_USER, Map.of(), steps));

        assertThat(outcome.finalStatus()).isEqualTo(ExecutionStatus.SUCCESS);
        // Compteurs existants inchanges : connexion d'essai comprise.
        assertThat(outcome.session()).isEqualTo(new SessionLogin.Counters(4, 0, 0));
        assertThat(outcome.csrf()).isEqualTo(new CsrfProtection.Counters(10, 0, 0));
        LiveStats.Measures m = measures(handle);
        // Par seconde, a partir du demarrage des VUs : une connexion par VU, un jeton avant chacune, un par ecriture.
        assertThat(m.auxiliary(AuxiliaryKind.SESSION_LOGIN).launched()).isEqualTo(3);
        assertThat(m.auxiliary(AuxiliaryKind.SESSION_LOGIN).completed()).isEqualTo(3);
        assertThat(m.auxiliary(AuxiliaryKind.SESSION_LOGIN).failures()).isZero();
        assertThat(m.auxiliary(AuxiliaryKind.CSRF_TOKEN).launched()).isEqualTo(9);
        assertThat(m.auxiliary(AuxiliaryKind.CSRF_TOKEN).failures()).isZero();
        assertThat(m.auxiliary(AuxiliaryKind.APPLICATION_TOKEN).launched()).isZero();
        assertThat(m.launched()).isEqualTo(6);
        assertThat(m.successes()).isEqualTo(6);
        assertThat(m.retries()).isZero();
        assertThat(m.virtualUsersStarted()).isEqualTo(3);
        assertThat(m.inFlightLast()).isZero();
        assertThat(m.businessReceptionEvidence()).isEqualTo(new LiveStats.ReceptionEvidenceCounts(6, 6, 0, 0));
        assertThat(m.completedAttemptsTotal()).isEqualTo(6 + 3 + 9);
        // Les annexes restent hors resultats.
        assertThat(handle.liveStats().totalRequests()).isEqualTo(6);
    }

    // ------------------------------------------------------------------ jeton de l'application

    private static ApplicationAuthSpec loginToken() {
        return new ApplicationAuthSpec(ApplicationAuthType.LOGIN_TOKEN,
                new ApplicationAuthConfig(null, null, null, null, null, null, "/auth/login", "{}", "$.data.token", null, null));
    }

    private static boolean isLogin(HttpExchange ex) {
        return ex.getRequestURI().getPath().equals("/auth/login");
    }

    private ScenarioExecutionOutcome runWithToken(String base, int iterations, RunningExecutionHandle handle) {
        return engine.execute(List.of(step(HttpMethod.GET, "/secure")), base, loginToken(),
                new LoadTestSpec(1, 0, null, iterations, 0, null), handle, List.of());
    }

    @Test
    void tokenRenewedAfterA401_oneApplicationTokenRequest_andOneRetryOfTheStep() throws IOException {
        AtomicInteger logins = new AtomicInteger();
        AtomicInteger acceptedWithFirstToken = new AtomicInteger();
        String base = start(ex -> {
            if (isLogin(ex)) {
                respond(ex, 200, "{\"data\":{\"token\":\"t-" + logins.incrementAndGet() + "\"}}");
                return;
            }
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            boolean ok = "Bearer t-2".equals(auth) || ("Bearer t-1".equals(auth) && acceptedWithFirstToken.incrementAndGet() <= 2);
            respond(ex, ok ? 200 : 401, "");
        });
        RunningExecutionHandle handle = new RunningExecutionHandle();

        ScenarioExecutionOutcome outcome = runWithToken(base, 4, handle);

        assertThat(outcome.stepOutcomes()).hasSize(4).allMatch(StepOutcome::success);
        LiveStats.Measures m = measures(handle);
        // Le premier jeton, obtenu avant le demarrage des VUs, n'est pas dans les mesures par seconde.
        assertThat(m.auxiliary(AuxiliaryKind.APPLICATION_TOKEN)).satisfies(t -> {
            assertThat(t.launched()).isEqualTo(1);
            assertThat(t.completed()).isEqualTo(1);
            assertThat(t.failures()).isZero();
        });
        assertThat(m.launched()).isEqualTo(4);
        assertThat(m.retries()).as("etape envoyee de nouveau avec le nouveau jeton").isEqualTo(1);
        // Le 401 qui a decide le nouvel essai est une reponse, sans resultat a lui.
        assertThat(m.businessReceptionEvidence()).isEqualTo(new LiveStats.ReceptionEvidenceCounts(5, 5, 0, 0));
        assertThat(m.completedAttemptsTotal()).as("4 + 1 nouvel essai + 1 jeton").isEqualTo(6);
    }

    @Test
    void failedTokenRequest_countedAsAFailedApplicationTokenRequest() throws IOException {
        AtomicInteger logins = new AtomicInteger();
        AtomicInteger secureCalls = new AtomicInteger();
        String base = start(ex -> {
            if (isLogin(ex)) {
                if (logins.incrementAndGet() == 1) respond(ex, 200, "{\"data\":{\"token\":\"t-1\"}}");
                else respond(ex, 500, "{\"error\":\"down\"}");
                return;
            }
            respond(ex, secureCalls.incrementAndGet() == 1 ? 200 : 401, "");
        });
        RunningExecutionHandle handle = new RunningExecutionHandle();

        runWithToken(base, 2, handle);

        LiveStats.Measures m = measures(handle);
        assertThat(m.auxiliary(AuxiliaryKind.APPLICATION_TOKEN).launched()).isEqualTo(1);
        assertThat(m.auxiliary(AuxiliaryKind.APPLICATION_TOKEN).failures()).isEqualTo(1);
        assertThat(m.retries()).as("aucun nouvel essai sans nouveau jeton").isZero();
        assertThat(m.failures(FailureKind.HTTP_4XX)).isEqualTo(1);
    }

    // ------------------------------------------------------------------ jeton CSRF refuse

    @Test
    void csrfTokenRefused_failedCsrfRequest_andTheWriteFailsBeforeBeingSent() throws IOException {
        AtomicInteger writes = new AtomicInteger();
        String base = start(ex -> {
            if (ex.getRequestURI().getPath().equals("/csrf")) {
                respond(ex, 503, "");
                return;
            }
            writes.incrementAndGet();
            respond(ex, 200, "");
        });
        ApplicationAuthSpec auth = ApplicationAuthSpec.none().withCsrf(new CsrfSpec("/csrf", CsrfTokenSource.HEADER, "X-CSRF-TOKEN",
                "X-CSRF-TOKEN", CsrfMethods.WRITES, CsrfScope.VIRTUAL_USER));
        RunningExecutionHandle handle = new RunningExecutionHandle();

        engine.execute(List.of(step(HttpMethod.POST, "/transfer")), base, auth, new LoadTestSpec(1, 0, null, 2, 0, null), handle, List.of());

        LiveStats.Measures m = measures(handle);
        assertThat(writes.get()).isZero();
        assertThat(m.auxiliary(AuxiliaryKind.CSRF_TOKEN).launched()).isEqualTo(2);
        assertThat(m.auxiliary(AuxiliaryKind.CSRF_TOKEN).failures()).isEqualTo(2);
        assertThat(m.launched()).isEqualTo(2);
        assertThat(m.failures(FailureKind.NOT_SENT)).isEqualTo(2);
        assertThat(m.businessReceptionEvidence()).as("aucune requete metier partie").isEqualTo(new LiveStats.ReceptionEvidenceCounts(0, 0, 0, 0));
        assertThat(m.completedAttemptsTotal()).as("seulement les 2 demandes de jeton").isEqualTo(2);
    }

    // ------------------------------------------------------------------ requete annexe coupee par l'annulation

    /** Relache les requetes retenues par le serveur (annulation demandee pendant leur traitement). */
    private final CountDownLatch release = new CountDownLatch(1);

    @AfterEach
    void releaseHeldRequests() {
        release.countDown();
    }

    /** Annulation demandee pendant le traitement de la requete, qui reste sans reponse : le VU est interrompu. */
    private void cancelAndHold(RunningExecutionHandle handle) {
        handle.requestCancellation();
        try {
            release.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void sessionLoginCutByTheCancellation_neitherCompletedNorFailed_likeTheBusinessRequestItPrepared() throws IOException {
        RunningExecutionHandle handle = new RunningExecutionHandle();
        AtomicInteger logins = new AtomicInteger();
        String base = start(ex -> {
            ex.getRequestBody().readAllBytes();
            // Connexion d'essai acceptee ; connexion du VU coupee par l'annulation.
            if (logins.incrementAndGet() == 1) {
                ex.getResponseHeaders().add("Set-Cookie", "SID=s; Path=/");
                respond(ex, 200, "");
            } else {
                cancelAndHold(handle);
            }
        });
        ApplicationAuthSpec session = new ApplicationAuthSpec(ApplicationAuthType.SESSION_LOGIN, new ApplicationAuthConfig(null, null,
                null, null, null, null, "/login", "{\"username\":\"u\"}", null, null, null, null, null, LoginBodyFormat.FORM, null, null,
                null));

        ScenarioExecutionOutcome outcome = engine.execute(List.of(step(HttpMethod.GET, "/a")), base, session,
                new LoadTestSpec(1, 0, null, 1, 0, null), handle, List.of());

        LiveStats.Measures m = measures(handle);
        assertThat(m.auxiliary(AuxiliaryKind.SESSION_LOGIN).launched()).isEqualTo(1);
        assertThat(m.auxiliary(AuxiliaryKind.SESSION_LOGIN).completed()).as("coupee, sans reponse").isZero();
        assertThat(m.auxiliary(AuxiliaryKind.SESSION_LOGIN).failures()).isZero();
        // Etape metier coupee elle aussi : ni resultat ni echec (VirtualUserLoop).
        assertThat(m.launched()).isEqualTo(1);
        assertThat(m.results()).isZero();
        assertThat(handle.liveStats().inFlight()).isZero();
        assertThat(m.completedAttemptsTotal()).isZero();
        // Compteurs de l'execution (rapport, V1) inchanges : la connexion coupee y reste un echec.
        assertThat(outcome.session()).isEqualTo(new SessionLogin.Counters(2, 1, 0));
    }

    @Test
    void csrfFetchCutByTheCancellation_neitherCompletedNorFailed() throws IOException {
        RunningExecutionHandle handle = new RunningExecutionHandle();
        String base = start(ex -> cancelAndHold(handle));
        ApplicationAuthSpec auth = ApplicationAuthSpec.none().withCsrf(new CsrfSpec("/csrf", CsrfTokenSource.HEADER, "X-CSRF-TOKEN",
                "X-CSRF-TOKEN", CsrfMethods.WRITES, CsrfScope.VIRTUAL_USER));

        ScenarioExecutionOutcome outcome = engine.execute(List.of(step(HttpMethod.POST, "/transfer")), base, auth,
                new LoadTestSpec(1, 0, null, 1, 0, null), handle, List.of());

        LiveStats.Measures m = measures(handle);
        assertThat(m.auxiliary(AuxiliaryKind.CSRF_TOKEN).launched()).isEqualTo(1);
        assertThat(m.auxiliary(AuxiliaryKind.CSRF_TOKEN).completed()).isZero();
        assertThat(m.auxiliary(AuxiliaryKind.CSRF_TOKEN).failures()).isZero();
        assertThat(m.results()).isZero();
        assertThat(outcome.csrf()).isEqualTo(new CsrfProtection.Counters(1, 1, 0));
    }

    @Test
    void applicationTokenRequestCutByTheCancellation_neitherCompletedNorFailed_theAnswered401StaysAResult() throws IOException {
        RunningExecutionHandle handle = new RunningExecutionHandle();
        AtomicInteger logins = new AtomicInteger();
        String base = start(ex -> {
            if (!isLogin(ex)) {
                respond(ex, 401, "");
            } else if (logins.incrementAndGet() == 1) {
                respond(ex, 200, "{\"data\":{\"token\":\"t-1\"}}");
            } else {
                cancelAndHold(handle);
            }
        });

        runWithToken(base, 1, handle);

        LiveStats.Measures m = measures(handle);
        assertThat(m.auxiliary(AuxiliaryKind.APPLICATION_TOKEN).launched()).isEqualTo(1);
        assertThat(m.auxiliary(AuxiliaryKind.APPLICATION_TOKEN).completed()).isZero();
        assertThat(m.auxiliary(AuxiliaryKind.APPLICATION_TOKEN).failures()).isZero();
        // Le 401 a eu une reponse : il reste un resultat, sans nouvel essai.
        assertThat(m.failures(FailureKind.HTTP_4XX)).isEqualTo(1);
        assertThat(m.retries()).isZero();
    }
}

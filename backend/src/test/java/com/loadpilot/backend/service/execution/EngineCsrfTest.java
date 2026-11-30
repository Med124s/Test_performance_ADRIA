package com.loadpilot.backend.service.execution;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.loadpilot.backend.enums.CsrfMethods;
import com.loadpilot.backend.enums.CsrfScope;
import com.loadpilot.backend.enums.CsrfTokenSource;
import com.loadpilot.backend.enums.ExecutionStatus;
import com.loadpilot.backend.enums.HttpMethod;
import com.loadpilot.backend.enums.RequestDetailMode;
import com.loadpilot.backend.service.auth.ApplicationAuthSpec;
import com.loadpilot.backend.service.auth.CsrfSpec;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Protection CSRF dans le moteur, portee par utilisateur virtuel : jeton lie a la session (cookie) de chaque VU,
 * recupere a la demande et une fois par iteration, lu dans un en-tete, le JSON, le HTML ou un cookie (double-submit),
 * envoye seulement sur les requetes concernees vers l'application, ${csrfToken}, echec de recuperation, masquage.
 */
class EngineCsrfTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ExecutorService EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();
    private static HttpServer server;
    private static String baseUrl;
    /** Session -> jeton CSRF qui lui est lie. */
    private static final Map<String, String> sessions = new ConcurrentHashMap<>();
    private static final AtomicInteger fetches = new AtomicInteger();
    /** En-tete X-CSRF-Token (ou "absent") recu par /echo, et corps recus. */
    private static final List<String> echoed = Collections.synchronizedList(new ArrayList<>());

    private final HttpClientExecutionEngine engine = new HttpClientExecutionEngine(5, MAPPER, EXECUTOR);

    @BeforeAll
    static void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 256);
        server.createContext("/", EngineCsrfTest::handle);
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        baseUrl = "http://localhost:" + server.getAddress().getPort();
    }

    @AfterAll
    static void stop() {
        server.stop(0);
        EXECUTOR.shutdown();
    }

    @BeforeEach
    void reset() {
        fetches.set(0);
        echoed.clear();
    }

    private static String cookie(HttpExchange ex, String name) {
        String header = ex.getRequestHeaders().getFirst("Cookie");
        if (header == null) return null;
        for (String pair : header.split(";")) {
            String[] kv = pair.trim().split("=", 2);
            if (kv.length == 2 && kv[0].equals(name)) return kv[1];
        }
        return null;
    }

    private static void handle(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        String body = "";
        int status = 200;
        switch (path) {
            // Ouverture de session : jeton lie a la session, en en-tete, en JSON et dans la page.
            case "/csrf", "/csrf-page" -> {
                fetches.incrementAndGet();
                String sid = UUID.randomUUID().toString();
                String token = "tok-" + UUID.randomUUID();
                sessions.put(sid, token);
                ex.getResponseHeaders().add("Set-Cookie", "SID=" + sid + "; Path=/");
                ex.getResponseHeaders().add("X-CSRF-Token", token);
                body = path.equals("/csrf") ? "{\"data\":{\"token\":\"" + token + "\"}}"
                        : "<html><head><meta name=\"_csrf\" content=\"" + token + "\"></head></html>";
            }
            // Double-submit : jeton en cookie, a renvoyer dans l'en-tete X-XSRF-TOKEN.
            case "/xsrf", "/xsrf-step" -> {
                if (path.equals("/xsrf")) fetches.incrementAndGet();
                ex.getResponseHeaders().add("Set-Cookie", "XSRF-TOKEN=x-" + UUID.randomUUID() + "; Path=/");
            }
            // Ecriture protegee : session ET jeton de cette session.
            case "/transfer" -> {
                String sid = cookie(ex, "SID");
                String token = ex.getRequestHeaders().getFirst("X-CSRF-Token");
                status = sid != null && token != null && token.equals(sessions.get(sid)) ? 200 : 403;
            }
            case "/double" -> {
                String xsrf = cookie(ex, "XSRF-TOKEN");
                status = xsrf != null && xsrf.equals(ex.getRequestHeaders().getFirst("X-XSRF-TOKEN")) ? 200 : 403;
            }
            case "/echo" -> {
                String header = ex.getRequestHeaders().getFirst("X-CSRF-Token");
                echoed.add(header == null ? "absent" : header);
                echoed.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            }
            default -> status = 404;
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) ex.getResponseBody().write(bytes);
        ex.close();
    }

    private static StepExecutionSpec step(HttpMethod method, String url, String headers, String body) {
        return new StepExecutionSpec(UUID.randomUUID(), method + " " + url, method, url, headers, body, 200, null, null, null, null, null, null);
    }

    private static ApplicationAuthSpec csrf(String fetchPath, CsrfTokenSource source, String location, String header, CsrfMethods methods) {
        return ApplicationAuthSpec.none().withCsrf(new CsrfSpec(fetchPath, source, location, header, methods, CsrfScope.VIRTUAL_USER));
    }

    private static ApplicationAuthSpec headerCsrf() {
        return csrf("/csrf", CsrfTokenSource.HEADER, "X-CSRF-Token", "X-CSRF-Token", CsrfMethods.WRITES);
    }

    private ScenarioExecutionOutcome run(List<StepExecutionSpec> steps, ApplicationAuthSpec auth, int vus, int iterations) {
        return run(steps, auth, vus, iterations, new RunningExecutionHandle());
    }

    private ScenarioExecutionOutcome run(List<StepExecutionSpec> steps, ApplicationAuthSpec auth, int vus, int iterations,
            RunningExecutionHandle handle) {
        return engine.execute(steps, baseUrl, auth, new LoadTestSpec(vus, 0, null, iterations, 0, null), handle, List.of());
    }

    @Test
    void tokenBoundToEachVirtualUserSession_fetchedOncePerIteration() {
        // Deux ecritures par iteration : un seul GET /csrf par VU et par iteration (cookies et jeton oublies ensemble).
        List<StepExecutionSpec> steps = List.of(step(HttpMethod.POST, "/transfer", null, null), step(HttpMethod.POST, "/transfer", null, null));

        ScenarioExecutionOutcome outcome = run(steps, headerCsrf(), 5, 3);

        assertThat(outcome.finalStatus()).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(outcome.stepOutcomes()).hasSize(30).allSatisfy(o -> assertThat(o.httpStatus()).isEqualTo(200));
        assertThat(fetches.get()).isEqualTo(15);
    }

    @Test
    void tokenReadInJson_orInAnHtmlPage() {
        List<StepExecutionSpec> steps = List.of(step(HttpMethod.POST, "/transfer", null, null));

        assertThat(run(steps, csrf("/csrf", CsrfTokenSource.JSON, "$.data.token", "X-CSRF-Token", CsrfMethods.WRITES), 2, 1).finalStatus())
                .isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(run(steps, csrf("/csrf-page", CsrfTokenSource.HTML, "meta[name=_csrf]::attr(content)", "X-CSRF-Token", CsrfMethods.WRITES),
                2, 1).finalStatus()).isEqualTo(ExecutionStatus.SUCCESS);
    }

    @Test
    void doubleSubmitCookie_readFromTheJar_fetchedOnlyWhenNotYetSet() {
        ApplicationAuthSpec auth = csrf("/xsrf", CsrfTokenSource.COOKIE, "XSRF-TOKEN", "X-XSRF-TOKEN", CsrfMethods.WRITES);

        // Cookie absent : GET /xsrf, puis le cookie est renvoye dans l'en-tete.
        ScenarioExecutionOutcome fetched = run(List.of(step(HttpMethod.POST, "/double", null, null)), auth, 2, 2);
        assertThat(fetched.finalStatus()).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(fetches.get()).isEqualTo(4);

        // Cookie deja pose par une etape du scenario : aucune requete de recuperation.
        fetches.set(0);
        ScenarioExecutionOutcome already = run(List.of(step(HttpMethod.GET, "/xsrf-step", null, null), step(HttpMethod.POST, "/double", null, null)),
                auth, 2, 2);
        assertThat(already.finalStatus()).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(fetches.get()).isZero();
    }

    @Test
    void writesOnly_neverToAnotherOrigin_theStepHeaderWins_andNoFetchWhenNothingNeedsIt() {
        String otherOrigin = "http://127.0.0.1:" + server.getAddress().getPort();
        List<StepExecutionSpec> steps = List.of(
                step(HttpMethod.GET, "/echo", null, null),
                step(HttpMethod.POST, otherOrigin + "/echo", null, "{}"),
                step(HttpMethod.POST, "/echo", "{\"X-CSRF-Token\":\"manuel\"}", "{}"));

        assertThat(run(steps, headerCsrf(), 1, 1).finalStatus()).isEqualTo(ExecutionStatus.SUCCESS);

        assertThat(echoed).containsExactly("absent", "", "absent", "{}", "manuel", "{}");
        assertThat(fetches.get()).as("aucune requete n'avait besoin du jeton").isZero();

        // « Toutes les requetes » : le GET vers l'application le porte aussi.
        echoed.clear();
        run(List.of(step(HttpMethod.GET, "/echo", null, null)), csrf("/csrf", CsrfTokenSource.HEADER, "X-CSRF-Token", "X-CSRF-Token", CsrfMethods.ALL), 1, 1);
        assertThat(echoed.get(0)).startsWith("tok-");
    }

    @Test
    void csrfTokenVariable_availableInTemplates_evenOnARequestThatDoesNotCarryTheHeader() {
        List<StepExecutionSpec> steps = List.of(step(HttpMethod.POST, "/echo", "{\"X-CSRF-Token\":\"${csrfToken}\"}", "{\"jeton\":\"${csrfToken}\"}"));

        assertThat(run(steps, headerCsrf(), 1, 1).finalStatus()).isEqualTo(ExecutionStatus.SUCCESS);

        assertThat(echoed.get(0)).startsWith("tok-");
        assertThat(echoed.get(1)).isEqualTo("{\"jeton\":\"" + echoed.get(0) + "\"}");
        assertThat(fetches.get()).isEqualTo(1);
    }

    @Test
    void fetchFailure_failsTheStepWithTheReason_andStopsTheIteration() {
        List<StepExecutionSpec> steps = List.of(step(HttpMethod.POST, "/transfer", null, null), step(HttpMethod.POST, "/transfer", null, null));

        ScenarioExecutionOutcome outcome = run(steps, csrf("/introuvable", CsrfTokenSource.HEADER, "X-CSRF-Token", "X-CSRF-Token", CsrfMethods.WRITES), 1, 1);

        assertThat(outcome.finalStatus()).isEqualTo(ExecutionStatus.FAILED);
        assertThat(outcome.stepOutcomes()).hasSize(1);
        assertThat(outcome.stepOutcomes().get(0).httpStatus()).as("requete de l'etape jamais envoyee").isNull();
        assertThat(outcome.stepOutcomes().get(0).error()).isEqualTo("Jeton CSRF : GET /introuvable a répondu HTTP 404 (attendu 2xx)");

        // Reponse sans le jeton attendu : raison de l'extracteur.
        ScenarioExecutionOutcome noHeader = run(steps.subList(0, 1), csrf("/csrf", CsrfTokenSource.HEADER, "X-Autre", "X-CSRF-Token", CsrfMethods.WRITES), 1, 1);
        assertThat(noHeader.stepOutcomes().get(0).error()).isEqualTo("Jeton CSRF introuvable après GET /csrf : en-tête « X-Autre » absent de la réponse");
    }

    @Test
    void requestDetail_tokenMasked_evenUnderAHeaderNameThatDoesNotSayToken() {
        RunningExecutionHandle handle = new RunningExecutionHandle();
        handle.detailRecorder(new RequestDetailRecorder(RequestDetailMode.FAILURES_AND_SAMPLE, 10_000_000));
        // Code attendu 201 : la requete est en echec, donc conservee dans le detail.
        StepExecutionSpec step = new StepExecutionSpec(UUID.randomUUID(), "echo", HttpMethod.POST, "/echo", null, "{}", 201, null, null, null,
                null, null, null);

        ScenarioExecutionOutcome outcome = run(List.of(step), csrf("/csrf", CsrfTokenSource.HEADER, "X-CSRF-Token", "X-Anti-Forgery", CsrfMethods.WRITES),
                1, 1, handle);

        RequestDetail detail = outcome.stepOutcomes().get(0).detail();
        assertThat(detail).isNotNull();
        assertThat(detail.requestHeaders()).containsEntry("X-Anti-Forgery", TestRunMasking.MASK);
        assertThat(detail.toString()).doesNotContain("tok-");
    }
}

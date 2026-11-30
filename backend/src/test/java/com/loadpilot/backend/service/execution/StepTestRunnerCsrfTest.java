package com.loadpilot.backend.service.execution;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.loadpilot.backend.dto.response.TestRunResponse;
import com.loadpilot.backend.enums.CsrfMethods;
import com.loadpilot.backend.enums.CsrfScope;
import com.loadpilot.backend.enums.CsrfTokenSource;
import com.loadpilot.backend.enums.HttpMethod;
import com.loadpilot.backend.service.auth.ApplicationAuthSpec;
import com.loadpilot.backend.service.auth.CsrfSpec;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** « Tester » un scenario avec la protection CSRF : meme jeton que le moteur, masque dans la requete affichee, echec explique. */
class StepTestRunnerCsrfTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static HttpServer server;
    private static String baseUrl;
    private static final Map<String, String> sessions = new ConcurrentHashMap<>();

    private final StepTestRunner runner = new StepTestRunner(5, 30, MAPPER);

    @BeforeAll
    static void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", StepTestRunnerCsrfTest::handle);
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        baseUrl = "http://localhost:" + server.getAddress().getPort();
    }

    @AfterAll
    static void stop() {
        server.stop(0);
    }

    private static void handle(HttpExchange ex) throws IOException {
        int status = 404;
        if (ex.getRequestURI().getPath().equals("/csrf")) {
            String sid = UUID.randomUUID().toString();
            String token = "tok-" + UUID.randomUUID();
            sessions.put(sid, token);
            ex.getResponseHeaders().add("Set-Cookie", "SID=" + sid + "; Path=/");
            ex.getResponseHeaders().add("X-CSRF-Token", token);
            status = 200;
        } else if (ex.getRequestURI().getPath().equals("/transfer")) {
            String cookie = String.valueOf(ex.getRequestHeaders().getFirst("Cookie"));
            String sid = cookie.startsWith("SID=") ? cookie.substring(4) : null;
            String token = ex.getRequestHeaders().getFirst("X-CSRF-Token");
            status = sid != null && token != null && token.equals(sessions.get(sid)) ? 200 : 403;
        }
        ex.sendResponseHeaders(status, -1);
        ex.close();
    }

    private static TestRunPlan plan(String fetchPath) {
        ApplicationAuthSpec auth = ApplicationAuthSpec.none()
                .withCsrf(new CsrfSpec(fetchPath, CsrfTokenSource.HEADER, "X-CSRF-Token", "X-CSRF-Token", CsrfMethods.WRITES, CsrfScope.VIRTUAL_USER));
        List<StepExecutionSpec> steps = List.of(
                new StepExecutionSpec(UUID.randomUUID(), "virement", HttpMethod.POST, "/transfer", null, null, 200, null, null, null, null, null, null),
                new StepExecutionSpec(UUID.randomUUID(), "second virement", HttpMethod.POST, "/transfer", null, null, 200, null, null, null, null, null, null));
        return new TestRunPlan(UUID.randomUUID(), baseUrl, auth, steps, Map.of());
    }

    @Test
    void sameTokenAsTheEngine_maskedInTheDisplayedRequest() throws Exception {
        TestRunResponse response = runner.run(plan("/csrf"), StepTestRunner.Listener.NONE);

        assertThat(response.success()).isTrue();
        assertThat(response.steps()).allSatisfy(s -> assertThat(s.status()).isEqualTo(TestRunResponse.PASSED));
        assertThat(response.steps().get(0).request().headers()).containsEntry("X-CSRF-Token", TestRunMasking.MASK);
        // Jamais la valeur, ni dans la requete affichee, ni dans les variables reutilisables.
        assertThat(MAPPER.writeValueAsString(response)).doesNotContain("tok-");
        assertThat(response.variables()).doesNotContainKey(CsrfProtection.TOKEN_VARIABLE);
    }

    @Test
    void tokenNotObtained_failedStepWithTheReason_nextStepsSkipped() {
        TestRunResponse response = runner.run(plan("/introuvable"), StepTestRunner.Listener.NONE);

        TestRunResponse.StepResult first = response.steps().get(0);
        assertThat(first.status()).isEqualTo(TestRunResponse.FAILED);
        assertThat(first.errorKind()).isEqualTo("CSRF");
        assertThat(first.error()).isEqualTo("Jeton CSRF : GET /introuvable a répondu HTTP 404 (attendu 2xx).");
        assertThat(response.steps().get(1).status()).isEqualTo(TestRunResponse.SKIPPED);
    }
}

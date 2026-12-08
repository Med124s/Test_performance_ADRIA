package com.loadpilot.backend.service.execution;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.loadpilot.backend.enums.ApplicationAuthType;
import com.loadpilot.backend.enums.ExecutionStatus;
import com.loadpilot.backend.enums.HttpMethod;
import com.loadpilot.backend.service.auth.ApplicationAuthConfig;
import com.loadpilot.backend.service.auth.ApplicationAuthSpec;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * OAuth2 Client Credentials dans le moteur, contre un vrai serveur local qui emet des jetons courts : jeton partage envoye en
 * Bearer, renouvele avant expiration et apres un 401, demandes comptees hors resultats ; Connexion auto comptee aussi.
 */
class EngineOAuthTest {

    private static final ExecutorService EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();

    private final HttpClientExecutionEngine engine = new HttpClientExecutionEngine(2, new ObjectMapper(), EXECUTOR);
    private HttpServer server;
    private final AtomicInteger tokenRequests = new AtomicInteger();
    /** Jetons emis et encore acceptes par l'API, avec leur expiration (nanoTime). */
    private final Map<String, Long> valid = new ConcurrentHashMap<>();
    private final Set<String> seen = ConcurrentHashMap.newKeySet();

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    /** Point de jeton (/oauth/token, jetons valables "lifetimeMs", annonces "expiresIn" s) et API protegee (/api/data, 50 ms). */
    private String start(long lifetimeMs, long expiresIn) throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            if (path.equals("/oauth/token")) {
                exchange.getRequestBody().readAllBytes();
                String token = "at-" + tokenRequests.incrementAndGet();
                valid.put(token, System.nanoTime() + lifetimeMs * 1_000_000);
                respond(exchange, 200, "{\"access_token\":\"" + token + "\",\"token_type\":\"Bearer\",\"expires_in\":" + expiresIn + "}");
                return;
            }
            String auth = String.valueOf(exchange.getRequestHeaders().getFirst("Authorization"));
            String token = auth.startsWith("Bearer ") ? auth.substring(7) : "";
            Long expiresAt = valid.get(token);
            sleep(50);
            if (expiresAt == null || System.nanoTime() > expiresAt) {
                respond(exchange, 401, "{\"error\":\"invalid_token\"}");
                return;
            }
            seen.add(token);
            respond(exchange, 200, "{\"ok\":true}");
        });
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        return "http://localhost:" + server.getAddress().getPort();
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static List<StepExecutionSpec> steps() {
        return List.of(new StepExecutionSpec(UUID.randomUUID(), "donnees", HttpMethod.GET, "/api/data", null, null, 200,
                null, null, null, null, null, null));
    }

    private static ApplicationAuthSpec oauth(String tokenUrl) {
        return new ApplicationAuthSpec(ApplicationAuthType.OAUTH2_CLIENT_CREDENTIALS,
                ApplicationAuthConfig.oauth2(tokenUrl, "demo", "s3cret", null, null, null));
    }

    private ScenarioExecutionOutcome run(String base, ApplicationAuthSpec auth, int vus, int iterations) {
        return engine.execute(steps(), base, auth, new LoadTestSpec(vus, 0, null, iterations, 0, null),
                new RunningExecutionHandle(), List.of());
    }

    @Test
    void sharedToken_renewedBeforeExpiry_noRequestRefused() throws IOException {
        // Jetons annonces pour 1 s (acceptes 1,5 s, marge pour une machine chargee) : renouveles a 0,9 s ;
        // 2 VUs x 30 requetes de 50 ms, environ 1,5 s.
        String base = start(1500, 1);

        ScenarioExecutionOutcome outcome = run(base, oauth("/oauth/token"), 2, 30);

        assertThat(outcome.finalStatus()).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(outcome.stepOutcomes()).hasSize(60).allMatch(StepOutcome::success);
        RenewableApplicationAuth.Counters counters = outcome.token();
        assertThat(counters.earlyRenewals()).isGreaterThanOrEqualTo(1);
        assertThat(counters.renewals()).isZero();
        assertThat(counters.failures()).isZero();
        assertThat(counters.requests()).isEqualTo(tokenRequests.get()).isEqualTo(1 + counters.earlyRenewals());
        assertThat(seen).hasSizeGreaterThanOrEqualTo(2);
    }

    @Test
    void tokenRefusedBeforeItsAnnouncedExpiry_renewedAfterThe401_stepReplayedOnce() throws IOException {
        // Jetons refuses apres 300 ms alors qu'ils sont annonces pour 1 h : seul le 401 les fait renouveler.
        String base = start(300, 3600);

        ScenarioExecutionOutcome outcome = run(base, oauth("/oauth/token"), 1, 12);

        assertThat(outcome.stepOutcomes()).hasSize(12).allMatch(StepOutcome::success);
        RenewableApplicationAuth.Counters counters = outcome.token();
        assertThat(counters.renewals()).isGreaterThanOrEqualTo(1);
        assertThat(counters.earlyRenewals()).isZero();
        assertThat(counters.requests()).isEqualTo(tokenRequests.get());
    }

    @Test
    void firstTokenRefused_executionFailed_counted() throws IOException {
        String base = start(1000, 1);

        ScenarioExecutionOutcome outcome = run(base, oauth("/no-such-token-endpoint"), 1, 1);

        assertThat(outcome.finalStatus()).isEqualTo(ExecutionStatus.FAILED);
        assertThat(outcome.errorMessage()).startsWith("Authentification : demande de jeton refusée (401");
        assertThat(outcome.stepOutcomes()).isEmpty();
        assertThat(outcome.token()).isEqualTo(new RenewableApplicationAuth.Counters(1, 1, 0, 0));
    }

    @Test
    void autoLogin_counted_otherAuthentications_not() throws IOException {
        String base = start(60_000, 60);
        ApplicationAuthSpec login = new ApplicationAuthSpec(ApplicationAuthType.LOGIN_TOKEN,
                new ApplicationAuthConfig(null, null, null, null, null, null, "/oauth/token", "{}", "$.access_token", null, null));

        assertThat(run(base, login, 1, 2).token()).isEqualTo(new RenewableApplicationAuth.Counters(1, 0, 0, 0));
        assertThat(run(base, ApplicationAuthSpec.none(), 1, 1).token()).isNull();
    }
}

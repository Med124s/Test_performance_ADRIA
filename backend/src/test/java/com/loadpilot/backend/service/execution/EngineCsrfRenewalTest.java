package com.loadpilot.backend.service.execution;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.loadpilot.backend.enums.ApplicationAuthType;
import com.loadpilot.backend.enums.CsrfMethods;
import com.loadpilot.backend.enums.CsrfScope;
import com.loadpilot.backend.enums.CsrfTokenSource;
import com.loadpilot.backend.enums.ExecutionStatus;
import com.loadpilot.backend.enums.HttpMethod;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Protection CSRF, lot 4 : un 403 obtenu avec un jeton le fait renouveler, avec un seul nouvel essai ; portee partagee
 * (un seul jeton pour l'execution, lie a la Connexion auto, recupere de nouveau apres un 401) ; compteurs de l'execution.
 */
class EngineCsrfRenewalTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ExecutorService EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();

    private final HttpClientExecutionEngine engine = new HttpClientExecutionEngine(5, MAPPER, EXECUTOR);
    private HttpServer server;
    private final AtomicInteger fetches = new AtomicInteger();

    @AfterEach
    void stopServer() {
        if (server != null) server.stop(0);
    }

    @AfterAll
    static void stopExecutor() {
        EXECUTOR.shutdown();
    }

    private String start(HttpHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 256);
        server.createContext("/", handler);
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        return "http://localhost:" + server.getAddress().getPort();
    }

    private static void respond(HttpExchange ex, int status, String body, String... headers) throws IOException {
        for (int i = 0; i + 1 < headers.length; i += 2) ex.getResponseHeaders().add(headers[i], headers[i + 1]);
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) ex.getResponseBody().write(bytes);
        ex.close();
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

    private static StepExecutionSpec step(HttpMethod method, String url) {
        return new StepExecutionSpec(UUID.randomUUID(), method + " " + url, method, url, null, null, 200, null, null, null, null, null, null);
    }

    private static CsrfSpec spec(CsrfScope scope) {
        return new CsrfSpec("/csrf", CsrfTokenSource.HEADER, "X-CSRF-Token", "X-CSRF-Token", CsrfMethods.WRITES, scope);
    }

    private static ApplicationAuthSpec loginWithSharedCsrf() {
        return new ApplicationAuthSpec(ApplicationAuthType.LOGIN_TOKEN,
                new ApplicationAuthConfig(null, null, null, null, null, null, "/login", "{}", "$.token", null, null))
                .withCsrf(spec(CsrfScope.SHARED));
    }

    private ScenarioExecutionOutcome run(String base, List<StepExecutionSpec> steps, ApplicationAuthSpec auth, int vus, int iterations) {
        return engine.execute(steps, base, auth, new LoadTestSpec(vus, 0, null, iterations, 0, null), new RunningExecutionHandle(), List.of());
    }

    // ------------------------------------------------------------------ portee par utilisateur virtuel

    /** Jeton de session qui change cote serveur : les deux premiers usages passent, puis 403 jusqu'a la recuperation suivante. */
    @Test
    void tokenRotatedByTheServer_403_renewedOnce_stepReplayed() throws IOException {
        Map<String, String> tokens = new ConcurrentHashMap<>();
        Map<String, AtomicInteger> uses = new ConcurrentHashMap<>();
        AtomicInteger transfers = new AtomicInteger();
        String base = start(ex -> {
            String sid = cookie(ex, "SID");
            if (ex.getRequestURI().getPath().equals("/csrf")) {
                fetches.incrementAndGet();
                String newSid = sid != null ? sid : UUID.randomUUID().toString();
                String token = "tok-" + UUID.randomUUID();
                tokens.put(newSid, token);
                uses.put(token, new AtomicInteger());
                respond(ex, 200, "", "Set-Cookie", "SID=" + newSid + "; Path=/", "X-CSRF-Token", token);
                return;
            }
            transfers.incrementAndGet();
            String token = ex.getRequestHeaders().getFirst("X-CSRF-Token");
            boolean ok = sid != null && token != null && token.equals(tokens.get(sid)) && uses.get(token).incrementAndGet() <= 2;
            respond(ex, ok ? 200 : 403, "");
        });
        List<StepExecutionSpec> steps = List.of(step(HttpMethod.POST, "/transfer"), step(HttpMethod.POST, "/transfer"),
                step(HttpMethod.POST, "/transfer"), step(HttpMethod.POST, "/transfer"), step(HttpMethod.POST, "/transfer"));

        ScenarioExecutionOutcome outcome = run(base, steps, ApplicationAuthSpec.none().withCsrf(spec(CsrfScope.VIRTUAL_USER)), 1, 1);

        assertThat(outcome.finalStatus()).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(outcome.stepOutcomes()).hasSize(5).allSatisfy(o -> assertThat(o.httpStatus()).isEqualTo(200));
        // 3e et 5e etapes : 403, nouveau jeton, nouvel essai. Les refus ne comptent pas dans les resultats.
        assertThat(transfers.get()).isEqualTo(7);
        assertThat(outcome.csrf()).isEqualTo(new CsrfProtection.Counters(3, 0, 2));
    }

    @Test
    void refusedAgainWithANewToken_failsAfterASingleRetry() throws IOException {
        AtomicInteger writes = new AtomicInteger();
        String base = start(ex -> {
            switch (ex.getRequestURI().getPath()) {
                case "/csrf" -> {
                    fetches.incrementAndGet();
                    respond(ex, 200, "", "X-CSRF-Token", "tok-" + UUID.randomUUID());
                }
                case "/forbidden" -> {
                    writes.incrementAndGet();
                    respond(ex, 403, "");
                }
                default -> respond(ex, 200, "");
            }
        });

        ScenarioExecutionOutcome outcome = run(base, List.of(step(HttpMethod.POST, "/forbidden"), step(HttpMethod.POST, "/next")),
                ApplicationAuthSpec.none().withCsrf(spec(CsrfScope.VIRTUAL_USER)), 1, 1);

        assertThat(outcome.finalStatus()).isEqualTo(ExecutionStatus.FAILED);
        StepOutcome refused = outcome.stepOutcomes().get(0);
        assertThat(refused.httpStatus()).isEqualTo(403);
        assertThat(refused.error()).isEqualTo("Reponse HTTP 403 (attendu 200) ; refusée de nouveau avec un nouveau jeton CSRF");
        assertThat(writes.get()).as("un seul nouvel essai").isEqualTo(2);
        assertThat(outcome.csrf()).isEqualTo(new CsrfProtection.Counters(2, 0, 1));
    }

    @Test
    void requestWithoutTheToken_403_isNotReplayed() throws IOException {
        AtomicInteger reads = new AtomicInteger();
        String base = start(ex -> {
            if (ex.getRequestURI().getPath().equals("/csrf")) fetches.incrementAndGet();
            else reads.incrementAndGet();
            respond(ex, 403, "");
        });

        // GET : non concerne par la protection (ecritures seulement), donc aucun jeton envoye.
        ScenarioExecutionOutcome outcome = run(base, List.of(step(HttpMethod.GET, "/private")),
                ApplicationAuthSpec.none().withCsrf(spec(CsrfScope.VIRTUAL_USER)), 1, 1);

        assertThat(outcome.stepOutcomes()).singleElement().satisfies(o -> assertThat(o.error()).isEqualTo("Reponse HTTP 403 (attendu 200)"));
        assertThat(reads.get()).isEqualTo(1);
        assertThat(outcome.csrf()).isEqualTo(new CsrfProtection.Counters(0, 0, 0));
    }

    // ------------------------------------------------------------------ portee partagee

    /**
     * Cible ou le jeton CSRF est lie au jeton de connexion (aucun cookie) : /login donne auth-N, /csrf le jeton de cette
     * connexion, /transfer exige les deux. "authLimit" : usages acceptes de auth-1 ; "csrfLimit" : usages du premier jeton CSRF.
     */
    private String sharedTarget(AtomicInteger logins, int authLimit, int csrfLimit) throws IOException {
        Map<String, String> csrfByAuth = new ConcurrentHashMap<>();
        AtomicInteger authUses = new AtomicInteger();
        AtomicInteger firstCsrfUses = new AtomicInteger();
        AtomicInteger issued = new AtomicInteger();
        return start(ex -> {
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            switch (ex.getRequestURI().getPath()) {
                case "/login" -> respond(ex, 200, "{\"token\":\"auth-" + logins.incrementAndGet() + "\"}");
                case "/csrf" -> {
                    fetches.incrementAndGet();
                    String token = "csrf-" + issued.incrementAndGet();
                    if (auth != null) csrfByAuth.put(auth, token);
                    respond(ex, auth != null ? 200 : 401, "", "X-CSRF-Token", token);
                }
                case "/transfer" -> {
                    boolean authOk = "Bearer auth-1".equals(auth) ? authUses.incrementAndGet() <= authLimit : auth != null && auth.startsWith("Bearer auth-");
                    if (!authOk) {
                        respond(ex, 401, "");
                        return;
                    }
                    String token = ex.getRequestHeaders().getFirst("X-CSRF-Token");
                    boolean csrfOk = token != null && token.equals(csrfByAuth.get(auth))
                            && (!token.equals("csrf-1") || firstCsrfUses.incrementAndGet() <= csrfLimit);
                    respond(ex, csrfOk ? 200 : 403, "");
                }
                default -> respond(ex, 404, "");
            }
        });
    }

    @Test
    void sharedScope_singleFetchForTheWholeExecution() throws IOException {
        AtomicInteger logins = new AtomicInteger();
        String base = sharedTarget(logins, Integer.MAX_VALUE, Integer.MAX_VALUE);

        ScenarioExecutionOutcome outcome = run(base, List.of(step(HttpMethod.POST, "/transfer"), step(HttpMethod.POST, "/transfer")),
                loginWithSharedCsrf(), 5, 3);

        assertThat(outcome.finalStatus()).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(outcome.stepOutcomes()).hasSize(30);
        assertThat(fetches.get()).isEqualTo(1);
        assertThat(outcome.csrf()).isEqualTo(new CsrfProtection.Counters(1, 0, 0));
    }

    @Test
    void sharedScope_403_renewedOnceForAllVirtualUsers() throws IOException {
        AtomicInteger logins = new AtomicInteger();
        // Premier jeton refuse apres 4 usages ; les suivants restent valides.
        String base = sharedTarget(logins, Integer.MAX_VALUE, 4);

        ScenarioExecutionOutcome outcome = run(base, List.of(step(HttpMethod.POST, "/transfer"), step(HttpMethod.POST, "/transfer")),
                loginWithSharedCsrf(), 5, 3);

        assertThat(outcome.finalStatus()).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(outcome.stepOutcomes()).hasSize(30).allSatisfy(o -> assertThat(o.httpStatus()).isEqualTo(200));
        // Plusieurs VU recoivent le 403 avec le meme jeton : un seul le renouvelle, les autres rejouent avec le nouveau.
        assertThat(fetches.get()).isEqualTo(2);
        assertThat(outcome.csrf()).isEqualTo(new CsrfProtection.Counters(2, 0, 1));
    }

    @Test
    void sharedScope_afterA401_tokenFetchedAgainWithTheNewLogin() throws IOException {
        AtomicInteger logins = new AtomicInteger();
        // Connexion auth-1 refusee apres 5 usages : reconnexion, puis jeton CSRF de la nouvelle connexion.
        String base = sharedTarget(logins, 5, Integer.MAX_VALUE);

        ScenarioExecutionOutcome outcome = run(base, List.of(step(HttpMethod.POST, "/transfer")), loginWithSharedCsrf(), 3, 4);

        assertThat(outcome.finalStatus()).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(outcome.stepOutcomes()).hasSize(12).allSatisfy(o -> assertThat(o.httpStatus()).isEqualTo(200));
        assertThat(logins.get()).as("connexion initiale + un renouvellement").isEqualTo(2);
        // Le jeton suit la connexion : aucun 403, une recuperation par connexion.
        assertThat(outcome.csrf()).isEqualTo(new CsrfProtection.Counters(2, 0, 0));
    }

    @Test
    void sharedScope_failedFetch_notRepeatedByEveryVirtualUser() throws IOException {
        String base = start(ex -> {
            switch (ex.getRequestURI().getPath()) {
                case "/login" -> respond(ex, 200, "{\"token\":\"auth-1\"}");
                case "/csrf" -> {
                    fetches.incrementAndGet();
                    respond(ex, 500, "");
                }
                default -> respond(ex, 200, "");
            }
        });

        ScenarioExecutionOutcome outcome = run(base, List.of(step(HttpMethod.POST, "/transfer")), loginWithSharedCsrf(), 4, 2);

        assertThat(outcome.finalStatus()).isEqualTo(ExecutionStatus.FAILED);
        assertThat(outcome.stepOutcomes()).hasSize(8)
                .allSatisfy(o -> assertThat(o.error()).isEqualTo("Jeton CSRF : GET /csrf a répondu HTTP 500 (attendu 2xx)"));
        // Echec rendu tel quel pendant la pause : une seule requete de recuperation.
        assertThat(fetches.get()).isEqualTo(1);
        assertThat(outcome.csrf()).isEqualTo(new CsrfProtection.Counters(1, 1, 0));
    }
}

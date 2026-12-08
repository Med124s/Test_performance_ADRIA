package com.loadpilot.backend.service.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.loadpilot.backend.enums.ApplicationAuthType;
import com.loadpilot.backend.enums.OAuthClientAuthMethod;
import com.loadpilot.backend.service.auth.ApplicationAuthConfig;
import com.loadpilot.backend.service.auth.ApplicationAuthSpec;
import com.loadpilot.backend.service.execution.ApplicationAuthenticationException.Kind;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * OAuth2 Client Credentials, contre un vrai point de jeton local : requete envoyee (formulaire, client en Basic ou dans le
 * corps, portee), jeton et duree de vie lus, erreurs lisibles ; renouvellement anticipe du jeton partage, avec une horloge
 * simulee.
 */
class OAuthClientCredentialsTest {

    private final ApplicationAuthenticator authenticator = new ApplicationAuthenticator(new ObjectMapper());
    private HttpServer server;
    /** Requetes recues par le point de jeton : en-tete Authorization et champs du formulaire. */
    private final List<Map<String, String>> received = new CopyOnWriteArrayList<>();

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    private String start(int status, String body) throws IOException {
        return start(exchange -> respond(exchange, status, body));
    }

    private String start(com.sun.net.httpserver.HttpHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", exchange -> {
            Map<String, String> fields = form(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            fields.put("@method", exchange.getRequestMethod());
            fields.put("@path", exchange.getRequestURI().getPath());
            fields.put("@contentType", String.valueOf(exchange.getRequestHeaders().getFirst("Content-Type")));
            fields.put("@authorization", String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
            received.add(fields);
            handler.handle(exchange);
        });
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        return "http://localhost:" + server.getAddress().getPort();
    }

    private static Map<String, String> form(String body) {
        Map<String, String> fields = new java.util.LinkedHashMap<>();
        if (body.isEmpty()) return fields;
        for (String pair : body.split("&")) {
            String[] kv = pair.split("=", 2);
            fields.put(URLDecoder.decode(kv[0], StandardCharsets.UTF_8), kv.length > 1 ? URLDecoder.decode(kv[1], StandardCharsets.UTF_8) : "");
        }
        return fields;
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", body.startsWith("{") ? "application/json" : "text/html");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static ApplicationAuthSpec oauth(String tokenUrl, String clientId, String secret, OAuthClientAuthMethod method, String scope) {
        return new ApplicationAuthSpec(ApplicationAuthType.OAUTH2_CLIENT_CREDENTIALS,
                ApplicationAuthConfig.oauth2(tokenUrl, clientId, secret, method, scope, null));
    }

    private ResolvedAuth authenticate(ApplicationAuthSpec spec, String base) {
        return authenticator.authenticate(spec, base, 2);
    }

    // ------------------------------------------------------------------ requete et reponse

    @Test
    void basicClientAuthentication_formBody_bearerTokenAndLifetime() throws IOException {
        String base = start(200, "{\"access_token\":\"at-1\",\"token_type\":\"Bearer\",\"expires_in\":300,\"scope\":\"read write\"}");

        ResolvedAuth auth = authenticate(oauth("/oauth/token", "demo client", "s3cret:&=", null, "read write"), base);

        assertThat(auth.headers()).isEqualTo(Map.of("Authorization", "Bearer at-1"));
        assertThat(auth.token()).isEqualTo("at-1");
        assertThat(auth.lifetime()).isEqualTo(Duration.ofSeconds(300));
        Map<String, String> request = received.get(0);
        assertThat(request.get("@method")).isEqualTo("POST");
        assertThat(request.get("@path")).isEqualTo("/oauth/token");
        assertThat(request.get("@contentType")).isEqualTo("application/x-www-form-urlencoded");
        assertThat(request.get("grant_type")).isEqualTo("client_credentials");
        assertThat(request.get("scope")).isEqualTo("read write");
        // client_secret_basic : identifiant et secret encodes comme un formulaire, puis en Base64 ; rien dans le corps.
        String basic = new String(Base64.getDecoder().decode(request.get("@authorization").substring("Basic ".length())), StandardCharsets.UTF_8);
        assertThat(basic).isEqualTo("demo+client:s3cret%3A%26%3D");
        assertThat(request).doesNotContainKeys("client_id", "client_secret");
    }

    @Test
    void postClientAuthentication_credentialsInTheBody_noAuthorizationHeader_noScopeWhenEmpty() throws IOException {
        String base = start(200, "{\"access_token\":\"at-2\",\"token_type\":\"bearer\",\"expires_in\":\"60\"}");

        ResolvedAuth auth = authenticate(oauth("/oauth/token", "demo", "s3cret", OAuthClientAuthMethod.CLIENT_SECRET_POST, null), base);

        assertThat(auth.token()).isEqualTo("at-2");
        assertThat(auth.lifetime()).isEqualTo(Duration.ofSeconds(60));
        Map<String, String> request = received.get(0);
        assertThat(request.get("@authorization")).isEqualTo("null");
        assertThat(request).containsEntry("client_id", "demo").containsEntry("client_secret", "s3cret").doesNotContainKey("scope");
    }

    @Test
    void absoluteTokenUrl_onAnotherServerThanTheApplication() throws IOException {
        String authServer = start(200, "{\"access_token\":\"at-3\",\"token_type\":\"Bearer\"}");

        ResolvedAuth auth = authenticate(oauth(authServer + "/realms/demo/token", "demo", "s3cret", null, null), "http://localhost:1/app");

        assertThat(auth.token()).isEqualTo("at-3");
        // Sans expires_in : duree inconnue, renouvellement apres un 401 seulement.
        assertThat(auth.lifetime()).isNull();
        assertThat(received.get(0).get("@path")).isEqualTo("/realms/demo/token");
    }

    // ------------------------------------------------------------------ erreurs

    @Test
    void refusedClient_oauthErrorShown_withoutTheSecret() throws IOException {
        String base = start(401, "{\"error\":\"invalid_client\",\"error_description\":\"Client inconnu ou secret incorrect.\"}");

        assertThatThrownBy(() -> authenticate(oauth("/oauth/token", "demo", "Sup3r-s3cret", null, null), base))
                .isInstanceOfSatisfying(ApplicationAuthenticationException.class, e -> {
                    assertThat(e.kind()).isEqualTo(Kind.REJECTED);
                    assertThat(e.httpStatus()).isEqualTo(401);
                    assertThat(e.getMessage())
                            .isEqualTo("demande de jeton refusée (401 : invalid_client — Client inconnu ou secret incorrect.)")
                            .doesNotContain("Sup3r-s3cret");
                });
    }

    @Test
    void unreadableResponses_explained() throws IOException {
        String base = start(exchange -> {
            switch (exchange.getRequestURI().getPath()) {
                case "/html" -> respond(exchange, 200, "<html>connexion</html>");
                case "/no-token" -> respond(exchange, 200, "{\"token_type\":\"Bearer\"}");
                case "/dpop" -> respond(exchange, 200, "{\"access_token\":\"x\",\"token_type\":\"DPoP\"}");
                case "/moved" -> {
                    exchange.getResponseHeaders().add("Location", "/login");
                    respond(exchange, 302, "");
                }
                default -> respond(exchange, 400, "{\"error\":\"invalid_scope\"}");
            }
        });

        assertFailure(base, "/html", Kind.INVALID_RESPONSE, "réponse du point de jeton non JSON (Content-Type text/html)");
        assertFailure(base, "/no-token", Kind.TOKEN_NOT_FOUND, "access_token absent de la réponse du point de jeton");
        assertFailure(base, "/dpop", Kind.INVALID_RESPONSE, "type de jeton « DPoP » non pris en charge (Bearer attendu)");
        // Redirection non suivie : un POST redirige deviendrait un GET.
        assertFailure(base, "/moved", Kind.REJECTED, "le point de jeton a répondu par une redirection (HTTP 302 vers /login) : vérifiez son URL");
        assertFailure(base, "/scope", Kind.REJECTED, "demande de jeton refusée (400 : invalid_scope)");
        assertThat(received).hasSize(5);
    }

    private void assertFailure(String base, String path, Kind kind, String message) {
        assertThatThrownBy(() -> authenticate(oauth(path, "demo", "s3cret", null, null), base))
                .isInstanceOfSatisfying(ApplicationAuthenticationException.class, e -> {
                    assertThat(e.kind()).isEqualTo(kind);
                    assertThat(e.getMessage()).isEqualTo(message);
                });
    }

    @Test
    void unreachableTokenEndpoint_explained() {
        assertThatThrownBy(() -> authenticate(oauth("http://localhost:1/oauth/token", "demo", "s3cret", null, null), "http://localhost:1"))
                .isInstanceOfSatisfying(ApplicationAuthenticationException.class, e -> {
                    assertThat(e.kind()).isEqualTo(Kind.UNREACHABLE);
                    assertThat(e.getMessage()).startsWith("demande de jeton impossible, ").endsWith(" sur http://localhost:1/oauth/token");
                });
    }

    // ------------------------------------------------------------------ renouvellement anticipe

    /** Point de jeton qui numerote ses jetons ; "fail" : refus 503 tant qu'il vaut true. */
    private String startNumbering(long expiresIn, java.util.concurrent.atomic.AtomicBoolean fail) throws IOException {
        AtomicInteger issued = new AtomicInteger();
        return start(exchange -> {
            if (fail.get()) {
                respond(exchange, 503, "{\"error\":\"temporarily_unavailable\"}");
                return;
            }
            respond(exchange, 200, "{\"access_token\":\"at-" + issued.incrementAndGet() + "\",\"token_type\":\"Bearer\",\"expires_in\":"
                    + expiresIn + "}");
        });
    }

    @Test
    void earlyRenewal_atNinetyPercentOfAShortLifetime_onceForAllVirtualUsers() throws IOException {
        java.util.concurrent.atomic.AtomicBoolean fail = new java.util.concurrent.atomic.AtomicBoolean();
        String base = startNumbering(100, fail);
        ApplicationAuthSpec spec = oauth("/oauth/token", "demo", "s3cret", null, null);
        AtomicLong clock = new AtomicLong();
        ResolvedAuth initial = authenticate(spec, base);
        RenewableApplicationAuth shared = new RenewableApplicationAuth(spec, initial, base, 2, authenticator, null, clock::get);

        // Jeton de 100 s : marge de 10 % (10 s), renouvele a partir de 90 s.
        clock.set(TimeUnit.SECONDS.toNanos(89));
        assertThat(shared.current().resolved().token()).isEqualTo("at-1");
        clock.set(TimeUnit.SECONDS.toNanos(90));
        RenewableApplicationAuth.Current renewed = shared.current();
        assertThat(renewed.resolved().token()).isEqualTo("at-2");
        assertThat(renewed.generation()).isEqualTo(1);
        // Les utilisateurs virtuels suivants recoivent ce jeton sans nouvelle demande.
        assertThat(shared.current().resolved().token()).isEqualTo("at-2");
        assertThat(received).hasSize(2);
        assertThat(shared.counters()).isEqualTo(new RenewableApplicationAuth.Counters(2, 0, 1, 0));
    }

    @Test
    void earlyRenewal_atMostThirtySecondsBeforeExpiry_forALongLifetime() throws IOException {
        String base = startNumbering(3600, new java.util.concurrent.atomic.AtomicBoolean());
        ApplicationAuthSpec spec = oauth("/oauth/token", "demo", "s3cret", null, null);
        AtomicLong clock = new AtomicLong();
        RenewableApplicationAuth shared = new RenewableApplicationAuth(spec, authenticate(spec, base), base, 2, authenticator, null, clock::get);

        clock.set(TimeUnit.SECONDS.toNanos(3569));
        assertThat(shared.current().resolved().token()).isEqualTo("at-1");
        clock.set(TimeUnit.SECONDS.toNanos(3570));
        assertThat(shared.current().resolved().token()).isEqualTo("at-2");
    }

    @Test
    void failedEarlyRenewal_keepsTheToken_retriesAfterFiveSeconds_thenA401StillRenews() throws IOException {
        java.util.concurrent.atomic.AtomicBoolean fail = new java.util.concurrent.atomic.AtomicBoolean();
        String base = startNumbering(100, fail);
        ApplicationAuthSpec spec = oauth("/oauth/token", "demo", "s3cret", null, null);
        AtomicLong clock = new AtomicLong();
        RenewableApplicationAuth shared = new RenewableApplicationAuth(spec, authenticate(spec, base), base, 2, authenticator, null, clock::get);

        fail.set(true);
        clock.set(TimeUnit.SECONDS.toNanos(90));
        assertThat(shared.current().resolved().token()).isEqualTo("at-1");
        clock.set(TimeUnit.SECONDS.toNanos(94));
        assertThat(shared.current().resolved().token()).isEqualTo("at-1");
        assertThat(received).hasSize(2);

        fail.set(false);
        clock.set(TimeUnit.SECONDS.toNanos(95));
        RenewableApplicationAuth.Current renewed = shared.current();
        assertThat(renewed.resolved().token()).isEqualTo("at-2");

        // Le jeton renouvele est refuse (401) : nouveau jeton, compte a part.
        assertThat(shared.renewAfter(renewed).resolved().token()).isEqualTo("at-3");
        assertThat(shared.counters()).isEqualTo(new RenewableApplicationAuth.Counters(4, 1, 1, 1));
    }

    @Test
    void unknownLifetime_noEarlyRenewal() throws IOException {
        String base = start(200, "{\"access_token\":\"at\",\"token_type\":\"Bearer\"}");
        ApplicationAuthSpec spec = oauth("/oauth/token", "demo", "s3cret", null, null);
        AtomicLong clock = new AtomicLong();
        RenewableApplicationAuth shared = new RenewableApplicationAuth(spec, authenticate(spec, base), base, 2, authenticator, null, clock::get);

        clock.set(TimeUnit.DAYS.toNanos(30));
        assertThat(shared.current().generation()).isZero();
        assertThat(received).hasSize(1);
        assertThat(shared.counters()).isEqualTo(new RenewableApplicationAuth.Counters(1, 0, 0, 0));
    }

    @Test
    void counters_onlyForAuthenticationsThatObtainAToken() {
        assertThat(RenewableApplicationAuth.failedFirstRequest(oauth("/t", "c", "s", null, null)))
                .isEqualTo(new RenewableApplicationAuth.Counters(1, 1, 0, 0));
        assertThat(RenewableApplicationAuth.failedFirstRequest(ApplicationAuthSpec.none())).isNull();
        RenewableApplicationAuth bearer = new RenewableApplicationAuth(new ApplicationAuthSpec(ApplicationAuthType.BEARER_TOKEN,
                new ApplicationAuthConfig("t", null, null, null, null, null, null, null, null, null, null)), ResolvedAuth.none(),
                "http://localhost:1", 2, authenticator, null);
        assertThat(bearer.counters()).isNull();
        assertThat(received.stream().map(r -> r.get("@path")).collect(Collectors.toList())).isEmpty();
    }
}

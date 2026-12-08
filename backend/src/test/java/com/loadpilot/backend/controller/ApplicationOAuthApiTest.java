package com.loadpilot.backend.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.loadpilot.backend.repository.AuditLogRepository;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * OAuth2 Client Credentials par l'API : enregistrement chiffre, vue sans secret, libelle du journal d'audit, test de
 * connexion contre un vrai point de jeton local (jeton obtenu, verifie, ou refus lisible).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ApplicationOAuthApiTest {

    private static final String SECRET = "Sup3r-oauth-s3cret";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private AuditLogRepository auditLogRepository;
    @MockBean private JwtDecoder jwtDecoder;
    private HttpServer server;

    private static final RequestPostProcessor ADMIN = jwt().jwt(j -> j.subject("oauth-admin").claim("preferred_username", "oauth-admin"))
            .authorities(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"));

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    /** Point de jeton (/oauth/token, client demo / SECRET en Basic) et endpoint protege (/api/me, Bearer at-1). */
    private String startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", exchange -> {
            String authorization = String.valueOf(exchange.getRequestHeaders().getFirst("Authorization"));
            if (exchange.getRequestURI().getPath().equals("/oauth/token")) {
                String expected = "Basic " + Base64.getEncoder().encodeToString(("demo:" + SECRET).getBytes(StandardCharsets.UTF_8));
                if (authorization.equals(expected)) {
                    respond(exchange, 200, "{\"access_token\":\"at-1\",\"token_type\":\"Bearer\",\"expires_in\":300}");
                } else {
                    respond(exchange, 401, "{\"error\":\"invalid_client\"}");
                }
                return;
            }
            respond(exchange, authorization.equals("Bearer at-1") ? 200 : 401, "{}");
        });
        server.start();
        return "http://localhost:" + server.getAddress().getPort();
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private MvcResult perform(MockHttpServletRequestBuilder builder, Object body) throws Exception {
        if (body != null) builder.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        return mockMvc.perform(builder.with(ADMIN)).andReturn();
    }

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private String create(String url, Map<String, Object> auth) throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of("name", "oauth-" + UUID.randomUUID(), "url", url));
        body.put("auth", auth);
        MvcResult result = perform(post("/api/applications"), body);
        assertThat(result.getResponse().getStatus()).isEqualTo(201);
        return json(result).get("id").asText();
    }

    @Test
    void oauthApplication_savedEncrypted_returnedWithoutTheSecret_auditedByLabel() throws Exception {
        String id = create("http://bank.test", Map.of("type", "OAUTH2_CLIENT_CREDENTIALS", "tokenUrl", "https://auth.test/realms/demo/token",
                "clientId", "demo", "clientSecret", SECRET, "clientAuthMethod", "CLIENT_SECRET_POST", "scope", "read write"));

        JsonNode auth = json(perform(get("/api/applications/" + id), null)).get("auth");
        assertThat(auth.get("type").asText()).isEqualTo("OAUTH2_CLIENT_CREDENTIALS");
        assertThat(auth.get("tokenUrl").asText()).isEqualTo("https://auth.test/realms/demo/token");
        assertThat(auth.get("clientId").asText()).isEqualTo("demo");
        assertThat(auth.get("clientAuthMethod").asText()).isEqualTo("CLIENT_SECRET_POST");
        assertThat(auth.get("scope").asText()).isEqualTo("read write");
        assertThat(auth.get("clientSecretConfigured").asBoolean()).isTrue();
        assertThat(auth.toString()).doesNotContain(SECRET);

        String stored = jdbc.queryForObject("SELECT auth_config FROM application WHERE id = ?", String.class, UUID.fromString(id));
        assertThat(stored).doesNotContain(SECRET).doesNotContain("auth.test");

        String audit = auditLogRepository.findAll().stream().filter(l -> id.equals(l.getTargetId()))
                .map(l -> String.valueOf(l.getChanges())).reduce("", String::concat);
        assertThat(audit).contains("OAuth2 (Client Credentials)").doesNotContain(SECRET);
    }

    @Test
    void invalidTokenUrl_refusedWithTheSameMessageAsTheForm() throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of("name", "oauth-" + UUID.randomUUID(), "url", "http://bank.test"));
        body.put("auth", Map.of("type", "OAUTH2_CLIENT_CREDENTIALS", "tokenUrl", "auth.test/token", "clientId", "demo", "clientSecret", "s"));

        MvcResult result = perform(post("/api/applications"), body);

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).contains("Le point de jeton est une URL complète");
    }

    @Test
    void connectionTest_tokenObtained_thenCheckedOnTheVerificationEndpoint() throws Exception {
        String base = startServer();
        String withVerification = create(base, Map.of("type", "OAUTH2_CLIENT_CREDENTIALS", "tokenUrl", base + "/oauth/token",
                "clientId", "demo", "clientSecret", SECRET, "verificationPath", "/api/me"));
        String tokenOnly = create(base, Map.of("type", "OAUTH2_CLIENT_CREDENTIALS", "tokenUrl", "/oauth/token",
                "clientId", "demo", "clientSecret", SECRET));

        JsonNode verified = json(perform(post("/api/applications/" + withVerification + "/test"), null));
        assertThat(verified.get("status").asText()).isEqualTo("CONNECTED");
        assertThat(verified.get("message").asText())
                .isEqualTo("Jeton obtenu (valable 300 s, renouvelé avant expiration) et accepté par /api/me (HTTP 200).");

        JsonNode obtained = json(perform(post("/api/applications/" + tokenOnly + "/test"), null));
        assertThat(obtained.get("status").asText()).isEqualTo("CONNECTED");
        assertThat(obtained.get("message").asText()).isEqualTo("Jeton obtenu (valable 300 s, renouvelé avant expiration).");
    }

    @Test
    void connectionTest_refusedClient_explained() throws Exception {
        String base = startServer();
        String id = create(base, Map.of("type", "OAUTH2_CLIENT_CREDENTIALS", "tokenUrl", "/oauth/token",
                "clientId", "demo", "clientSecret", "wrong-secret"));

        JsonNode result = json(perform(post("/api/applications/" + id + "/test"), null));

        assertThat(result.get("status").asText()).isEqualTo("FAILED");
        assertThat(result.get("message").asText()).isEqualTo("Demande de jeton refusée (401 : invalid_client).");
        assertThat(result.get("httpStatus").asInt()).isEqualTo(401);
    }
}

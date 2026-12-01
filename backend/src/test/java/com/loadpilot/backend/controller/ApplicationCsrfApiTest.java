package com.loadpilot.backend.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.loadpilot.backend.repository.AuditLogRepository;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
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
 * Protection CSRF d'une application par l'API : enregistrement en clair (aucun secret), valeurs par defaut, mise a
 * jour sans section = inchangee, desactivation, refus lisibles, independance vis-a-vis des identifiants dans le
 * journal d'audit.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ApplicationCsrfApiTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private AuditLogRepository auditLogRepository;
    @MockBean private JwtDecoder jwtDecoder;

    private static final RequestPostProcessor ADMIN = jwt().jwt(j -> j.subject("csrf-admin").claim("preferred_username", "csrf-admin"))
            .authorities(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"));

    private MvcResult perform(MockHttpServletRequestBuilder builder, Object body) throws Exception {
        if (body != null) builder.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        return mockMvc.perform(builder.with(ADMIN)).andReturn();
    }

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private static Map<String, Object> app(String name, Map<String, Object> csrf) {
        Map<String, Object> body = new HashMap<>(Map.of("name", name, "url", "http://app.test"));
        if (csrf != null) body.put("csrf", csrf);
        return body;
    }

    private String audit(String id) {
        return auditLogRepository.findAll().stream().filter(l -> id.equals(l.getTargetId())).map(l -> String.valueOf(l.getChanges()))
                .reduce("", String::concat);
    }

    @Test
    void newApplication_withoutCsrf_isDisabled() throws Exception {
        JsonNode created = json(perform(post("/api/applications"), app("csrf-none-" + UUID.randomUUID(), null)));

        assertThat(created.get("csrf").get("enabled").asBoolean()).isFalse();
        assertThat(created.get("csrf").get("fetchPath").isNull()).isTrue();
        assertThat(jdbc.queryForObject("SELECT csrf_fetch_path FROM application WHERE id = ?", String.class,
                UUID.fromString(created.get("id").asText()))).isNull();
    }

    @Test
    void enabled_storedAndReturned_keptWithoutSection_thenDisabled_auditedApartFromCredentials() throws Exception {
        String name = "csrf-" + UUID.randomUUID();
        MvcResult result = perform(post("/api/applications"), app(name,
                Map.of("enabled", true, "fetchPath", "/api/csrf", "tokenSource", "COOKIE", "tokenLocation", "XSRF-TOKEN", "headerName", "X-XSRF-TOKEN")));
        assertThat(result.getResponse().getStatus()).isEqualTo(201);
        JsonNode csrf = json(result).get("csrf");
        assertThat(csrf.get("enabled").asBoolean()).isTrue();
        assertThat(csrf.get("fetchPath").asText()).isEqualTo("/api/csrf");
        assertThat(csrf.get("tokenSource").asText()).isEqualTo("COOKIE");
        assertThat(csrf.get("tokenLocation").asText()).isEqualTo("XSRF-TOKEN");
        assertThat(csrf.get("headerName").asText()).isEqualTo("X-XSRF-TOKEN");
        assertThat(csrf.get("methods").asText()).as("ecritures par defaut").isEqualTo("WRITES");
        assertThat(csrf.get("scope").asText()).as("par utilisateur virtuel par defaut").isEqualTo("VIRTUAL_USER");
        String id = json(result).get("id").asText();
        // Aucun secret : colonnes en clair.
        assertThat(jdbc.queryForObject("SELECT csrf_token_location FROM application WHERE id = ?", String.class, UUID.fromString(id)))
                .isEqualTo("XSRF-TOKEN");

        // Mise a jour sans section CSRF (ex. renommage) : reglages conserves.
        JsonNode renamed = json(perform(put("/api/applications/" + id), app(name + "-bis", null)));
        assertThat(renamed.get("csrf").get("headerName").asText()).isEqualTo("X-XSRF-TOKEN");
        assertThat(json(perform(get("/api/applications/" + id), null)).get("csrf").get("enabled").asBoolean()).isTrue();

        // Changement des requetes concernees : journal avec avant -> apres lisible, sans « Identifiants modifies ».
        perform(put("/api/applications/" + id), app(name + "-bis", Map.of("enabled", true, "fetchPath", "/api/csrf", "tokenSource", "COOKIE",
                "tokenLocation", "XSRF-TOKEN", "headerName", "X-XSRF-TOKEN", "methods", "ALL")));
        assertThat(audit(id)).contains("Jeton CSRF : requêtes").contains("Toutes").contains("cookie XSRF-TOKEN")
                .doesNotContain("Identifiants d’authentification");

        // Desactivation : tout est efface.
        JsonNode disabled = json(perform(put("/api/applications/" + id), app(name + "-bis", Map.of("enabled", false))));
        assertThat(disabled.get("csrf").get("enabled").asBoolean()).isFalse();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM application WHERE id = ? AND csrf_token_source IS NULL AND csrf_header_name IS NULL",
                Integer.class, UUID.fromString(id))).isEqualTo(1);
        assertThat(audit(id)).contains("Désactivée");
    }

    @Test
    void invalidSettings_refusedWithAReadableMessage_andNothingStored() throws Exception {
        MvcResult absolute = perform(post("/api/applications"), app("csrf-ko-" + UUID.randomUUID(),
                Map.of("enabled", true, "fetchPath", "https://ailleurs.test/csrf", "tokenLocation", "X-CSRF-Token")));
        assertThat(absolute.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(absolute).get("message").asText()).contains("commençant par /");

        MvcResult shared = perform(post("/api/applications"), app("csrf-ko-" + UUID.randomUUID(),
                Map.of("enabled", true, "fetchPath", "/api/csrf", "tokenLocation", "X-CSRF-Token", "scope", "SHARED")));
        assertThat(shared.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(shared).get("message").asText()).contains("Connexion auto");
    }

    @Test
    void sharedScope_withAutomaticLogin_isAccepted() throws Exception {
        Map<String, Object> body = app("csrf-shared-" + UUID.randomUUID(),
                Map.of("enabled", true, "fetchPath", "/api/csrf", "tokenSource", "JSON", "tokenLocation", "$.token", "scope", "SHARED"));
        body.put("auth", Map.of("type", "LOGIN_TOKEN", "loginPath", "/api/auth/login", "loginBody", "{\"user\":\"agent\"}", "tokenJsonPath", "$.token"));

        MvcResult result = perform(post("/api/applications"), body);

        assertThat(result.getResponse().getStatus()).isEqualTo(201);
        assertThat(json(result).get("csrf").get("scope").asText()).isEqualTo("SHARED");
    }

    @Test
    void connectionTest_alsoFetchesTheToken_andFailsWithoutIt() throws Exception {
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("localhost", 0), 0);
        server.createContext("/", ex -> {
            boolean csrf = ex.getRequestURI().getPath().equals("/csrf");
            if (csrf) ex.getResponseHeaders().add("X-CSRF-Token", "tok-123");
            ex.sendResponseHeaders(csrf || ex.getRequestURI().getPath().equals("/") ? 200 : 404, -1);
            ex.close();
        });
        server.start();
        try {
            Map<String, Object> body = app("csrf-test-" + UUID.randomUUID(), Map.of("enabled", true, "fetchPath", "/csrf", "tokenLocation", "X-CSRF-Token"));
            body.put("url", "http://localhost:" + server.getAddress().getPort());
            String id = json(perform(post("/api/applications"), body)).get("id").asText();

            JsonNode ok = json(perform(post("/api/applications/" + id + "/test"), null));
            assertThat(ok.get("status").asText()).isEqualTo("CONNECTED");
            assertThat(ok.get("message").asText()).isEqualTo("Application joignable (HTTP 200). Jeton CSRF obtenu (GET /csrf).");

            body.put("csrf", Map.of("enabled", true, "fetchPath", "/introuvable", "tokenLocation", "X-CSRF-Token"));
            perform(put("/api/applications/" + id), body);
            JsonNode ko = json(perform(post("/api/applications/" + id + "/test"), null));
            assertThat(ko.get("status").asText()).isEqualTo("FAILED");
            assertThat(ko.get("message").asText())
                    .isEqualTo("Application joignable (HTTP 200). Jeton CSRF : GET /introuvable a répondu HTTP 404 (attendu 2xx).");
            assertThat(auditLogRepository.findAll().stream().filter(l -> id.equals(l.getTargetId())).map(l -> l.getDescription()))
                    .contains("Test de connexion : jeton CSRF non obtenu");
        } finally {
            server.stop(0);
        }
    }
}

package com.loadpilot.backend.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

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

/** Mode Session par l'API : enregistrement chiffre, vue sans identifiants, refus lisible, libelle du journal d'audit sans identifiants. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ApplicationSessionApiTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private AuditLogRepository auditLogRepository;
    @MockBean private JwtDecoder jwtDecoder;

    private static final RequestPostProcessor ADMIN = jwt().jwt(j -> j.subject("session-admin").claim("preferred_username", "session-admin"))
            .authorities(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"));

    private MvcResult perform(MockHttpServletRequestBuilder builder, Object body) throws Exception {
        if (body != null) builder.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        return mockMvc.perform(builder.with(ADMIN)).andReturn();
    }

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private static Map<String, Object> app(Map<String, Object> auth) {
        Map<String, Object> body = new HashMap<>(Map.of("name", "session-" + UUID.randomUUID(), "url", "http://bank.test"));
        body.put("auth", auth);
        return body;
    }

    @Test
    void sessionApplication_savedEncrypted_returnedWithoutCredentials_auditedByLabel() throws Exception {
        MvcResult result = perform(post("/api/applications"), app(Map.of("type", "SESSION_LOGIN", "loginPath", "/login",
                "loginBody", "{\"username\":\"agent001\",\"password\":\"S3cret-session\"}", "loginBodyFormat", "FORM",
                "sessionCookieName", "JSESSIONID", "reloginEachIteration", true)));

        assertThat(result.getResponse().getStatus()).isEqualTo(201);
        String id = json(result).get("id").asText();
        JsonNode auth = json(perform(get("/api/applications/" + id), null)).get("auth");
        assertThat(auth.get("type").asText()).isEqualTo("SESSION_LOGIN");
        assertThat(auth.get("loginPath").asText()).isEqualTo("/login");
        assertThat(auth.get("loginBodyFormat").asText()).isEqualTo("FORM");
        assertThat(auth.get("sessionCookieName").asText()).isEqualTo("JSESSIONID");
        assertThat(auth.get("reloginEachIteration").asBoolean()).isTrue();
        assertThat(auth.get("loginBodyConfigured").asBoolean()).isTrue();
        assertThat(auth.toString()).doesNotContain("S3cret-session");

        String stored = jdbc.queryForObject("SELECT auth_config FROM application WHERE id = ?", String.class, UUID.fromString(id));
        assertThat(stored).doesNotContain("S3cret-session").doesNotContain("JSESSIONID");

        String audit = auditLogRepository.findAll().stream().filter(l -> id.equals(l.getTargetId()))
                .map(l -> String.valueOf(l.getChanges())).reduce("", String::concat);
        assertThat(audit).contains("Session (cookies)").doesNotContain("S3cret-session");
    }

    @Test
    void invalidSession_refusedWithTheSameMessageAsTheForm() throws Exception {
        MvcResult result = perform(post("/api/applications"), app(Map.of("type", "SESSION_LOGIN", "loginPath", "/login",
                "loginBody", "{\"user\":{\"name\":\"a\"}}", "loginBodyFormat", "FORM")));

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains("Pour un formulaire, indiquez un objet JSON aux valeurs simples");
    }
}

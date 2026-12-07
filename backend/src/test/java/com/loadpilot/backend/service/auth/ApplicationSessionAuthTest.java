package com.loadpilot.backend.service.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.loadpilot.backend.dto.request.ApplicationAuthRequest;
import com.loadpilot.backend.dto.response.ApplicationAuthResponse;
import com.loadpilot.backend.entity.Application;
import com.loadpilot.backend.enums.ApplicationAuthType;
import com.loadpilot.backend.enums.LoginBodyFormat;
import com.loadpilot.backend.exception.LoadConfigurationException;
import org.junit.jupiter.api.Test;

/** Mode Session : validation (memes messages que l'interface), vue sans secret, configuration copiee au lancement. */
class ApplicationSessionAuthTest {

    private final ApplicationAuthSupport support = new ApplicationAuthSupport(new ObjectMapper());

    private static final String BODY = "{\"username\":\"${username}\",\"password\":\"${password}\"}";

    private static ApplicationAuthRequest session(String path, String body, LoginBodyFormat format, String cookie, String page,
            String verification, Boolean relogin) {
        return new ApplicationAuthRequest(ApplicationAuthType.SESSION_LOGIN, null, null, null, null, null, null, path, body, null, null,
                null, verification, null, format, cookie, page, relogin);
    }

    private static Application app() {
        return Application.builder().name("app").url("http://localhost:1").build();
    }

    private Application saved(ApplicationAuthRequest request) {
        Application app = app();
        support.apply(request, app, true);
        return app;
    }

    private void rejected(ApplicationAuthRequest request, String message) {
        assertThatThrownBy(() -> support.apply(request, app(), true))
                .isInstanceOf(LoadConfigurationException.class).hasMessage(message);
    }

    @Test
    void minimal_jsonBody_sessionKept_nothingElseRequired() {
        Application app = saved(session(" /login ", BODY, null, " ", "", null, null));

        ApplicationAuthSpec spec = support.toSpec(app);
        assertThat(spec.type()).isEqualTo(ApplicationAuthType.SESSION_LOGIN);
        ApplicationAuthConfig c = spec.config();
        assertThat(c.loginPath()).isEqualTo("/login");
        assertThat(c.loginBody()).isEqualTo(BODY);
        assertThat(c.loginBodyFormat()).isNull();
        assertThat(c.sessionCookieName()).isNull();
        assertThat(c.loginPagePath()).isNull();
        assertThat(c.verificationPath()).isNull();
        assertThat(c.reloginEachIteration()).isNull();
    }

    @Test
    void allOptions_storedAndReturned_withoutTheCredentials() {
        Application app = saved(session("/login", "{\"username\":\"agent\",\"password\":\"s3cret\"}", LoginBodyFormat.FORM, "JSESSIONID",
                "/login-page", "/api/me", true));

        ApplicationAuthResponse response = support.toResponse(app);

        assertThat(response.type()).isEqualTo(ApplicationAuthType.SESSION_LOGIN);
        assertThat(response.loginPath()).isEqualTo("/login");
        assertThat(response.loginBodyFormat()).isEqualTo(LoginBodyFormat.FORM);
        assertThat(response.sessionCookieName()).isEqualTo("JSESSIONID");
        assertThat(response.loginPagePath()).isEqualTo("/login-page");
        assertThat(response.verificationPath()).isEqualTo("/api/me");
        assertThat(response.reloginEachIteration()).isTrue();
        assertThat(response.loginBodyConfigured()).isTrue();
        assertThat(response.toString()).doesNotContain("s3cret");
    }

    @Test
    void blankBodyOnUpdate_keepsStoredCredentials() {
        Application app = saved(session("/login", BODY, null, null, null, null, null));

        support.apply(session("/signin", "", null, "SESSION", null, null, false), app, false);

        assertThat(support.toSpec(app).config().loginBody()).isEqualTo(BODY);
        assertThat(support.toSpec(app).config().loginPath()).isEqualTo("/signin");
        assertThat(support.toSpec(app).config().reloginEachIteration()).isNull();
    }

    @Test
    void pathAndCredentials_areRequired() {
        rejected(session(" ", BODY, null, null, null, null, null), "Indiquez l'endpoint de connexion (ex : /api/auth/login).");
        rejected(session("/log in", BODY, null, null, null, null, null), "Le chemin ne doit pas contenir d'espace.");
        rejected(session("/login", "", null, null, null, null, null), "Indiquez les identifiants envoyés (JSON).");
        rejected(session("/login", "username=a", null, null, null, null, null), "Le corps doit être un JSON valide.");
    }

    @Test
    void formBody_mustBeAnObjectOfSimpleValues() {
        rejected(session("/login", "[\"a\"]", LoginBodyFormat.FORM, null, null, null, null), ApplicationAuthSupport.FORM_BODY_MESSAGE);
        rejected(session("/login", "{\"user\":{\"name\":\"a\"}}", LoginBodyFormat.FORM, null, null, null, null),
                ApplicationAuthSupport.FORM_BODY_MESSAGE);
        assertThat(saved(session("/login", "{\"username\":\"a\",\"remember\":true,\"pin\":1234}", LoginBodyFormat.FORM, null, null,
                null, null)).getAuthType()).isEqualTo(ApplicationAuthType.SESSION_LOGIN);
    }

    @Test
    void storedBody_isCheckedWhenSwitchingToForm() {
        Application app = saved(session("/login", "[1, 2]", null, null, null, null, null));

        assertThatThrownBy(() -> support.apply(session("/login", "", LoginBodyFormat.FORM, null, null, null, null), app, false))
                .hasMessage(ApplicationAuthSupport.FORM_BODY_MESSAGE);
    }

    @Test
    void optionalFields_areValidated() {
        rejected(session("/login", BODY, null, "JSESSION ID", null, null, null), "Nom de cookie invalide (ex : JSESSIONID).");
        rejected(session("/login", BODY, null, null, "login", null, null), ApplicationAuthSupport.LOGIN_PAGE_MESSAGE);
        rejected(session("/login", BODY, null, null, "http://other/login", null, null), ApplicationAuthSupport.LOGIN_PAGE_MESSAGE);
        rejected(session("/login", BODY, null, null, "/${page}", null, null), ApplicationAuthSupport.LOGIN_PAGE_MESSAGE);
        rejected(session("/login", BODY, null, null, null, "/api/ me", null), "L'endpoint de vérification ne doit pas contenir d'espace.");
    }

    @Test
    void noAuthenticationHeader_soAnyCsrfHeaderIsFree() {
        assertThat(support.authHeaderName(saved(session("/login", BODY, null, null, null, null, null)))).isNull();
    }
}

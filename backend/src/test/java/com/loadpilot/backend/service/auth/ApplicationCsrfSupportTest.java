package com.loadpilot.backend.service.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.loadpilot.backend.dto.request.ApplicationAuthRequest;
import com.loadpilot.backend.dto.request.ApplicationCsrfRequest;
import com.loadpilot.backend.dto.response.ApplicationCsrfResponse;
import com.loadpilot.backend.entity.Application;
import com.loadpilot.backend.enums.ApiKeyLocation;
import com.loadpilot.backend.enums.ApplicationAuthType;
import com.loadpilot.backend.enums.CsrfMethods;
import com.loadpilot.backend.enums.CsrfScope;
import com.loadpilot.backend.enums.CsrfTokenSource;
import com.loadpilot.backend.exception.LoadConfigurationException;
import org.junit.jupiter.api.Test;

/** Protection CSRF d'une application : valeurs par defaut, regles de saisie, liens avec l'authentification. */
class ApplicationCsrfSupportTest {

    private final ApplicationAuthSupport authSupport = new ApplicationAuthSupport(new ObjectMapper());
    private final ApplicationCsrfSupport support = new ApplicationCsrfSupport(authSupport);

    private static ApplicationCsrfRequest csrf(String fetchPath, CsrfTokenSource source, String location, String header, CsrfScope scope) {
        return new ApplicationCsrfRequest(true, fetchPath, source, location, header, null, scope);
    }

    private static Application app() {
        return Application.builder().name("app").url("http://localhost:1").authType(ApplicationAuthType.NONE).build();
    }

    private Application loginApp() {
        Application app = app();
        authSupport.apply(new ApplicationAuthRequest(ApplicationAuthType.LOGIN_TOKEN, null, null, null, null, null, null,
                "/api/auth/login", "{\"user\":\"agent\"}", "$.token", null, null), app, true);
        return app;
    }

    private void refused(ApplicationCsrfRequest request, Application app, String message) {
        assertThatThrownBy(() -> support.apply(request, app, true)).isInstanceOf(LoadConfigurationException.class).hasMessageContaining(message);
    }

    @Test
    void creation_withoutSection_isDisabled() {
        Application app = app();
        support.apply(null, app, true);

        assertThat(ApplicationCsrfSupport.enabled(app)).isFalse();
        assertThat(support.toResponse(app)).isEqualTo(new ApplicationCsrfResponse(false, null, null, null, null, null, null, false));
    }

    @Test
    void enabled_withOnlyThePathAndLocation_takesTheDefaults() {
        Application app = app();
        support.apply(csrf(" /api/csrf ", null, " X-CSRF-Token ", "  ", null), app, true);

        ApplicationCsrfResponse r = support.toResponse(app);
        assertThat(r.enabled()).isTrue();
        assertThat(r.fetchPath()).isEqualTo("/api/csrf");
        assertThat(r.tokenSource()).isEqualTo(CsrfTokenSource.HEADER);
        assertThat(r.tokenLocation()).isEqualTo("X-CSRF-Token");
        assertThat(r.headerName()).isEqualTo(ApplicationCsrfSupport.DEFAULT_HEADER_NAME);
        assertThat(r.methods()).isEqualTo(CsrfMethods.WRITES);
        assertThat(r.scope()).isEqualTo(CsrfScope.VIRTUAL_USER);
    }

    @Test
    void eachSource_acceptsItsOwnSyntax() {
        Application app = app();
        support.apply(csrf("/", CsrfTokenSource.COOKIE, "XSRF-TOKEN", "X-XSRF-TOKEN", null), app, true);
        assertThat(app.getCsrfTokenLocation()).isEqualTo("XSRF-TOKEN");
        support.apply(csrf("/api/csrf", CsrfTokenSource.JSON, "$.data.csrfToken", null, null), app, false);
        assertThat(app.getCsrfTokenSource()).isEqualTo(CsrfTokenSource.JSON);
        support.apply(csrf("/form", CsrfTokenSource.HTML, "meta[name=_csrf]::attr(content)", null, null), app, false);
        assertThat(app.getCsrfTokenLocation()).isEqualTo("meta[name=_csrf]::attr(content)");
    }

    @Test
    void fetchPath_isAFixedPathOfTheApplication() {
        refused(csrf(null, null, "X-CSRF-Token", null, null), app(), "Indiquez l'endpoint qui fournit le jeton CSRF");
        refused(csrf("/api/ csrf", null, "X-CSRF-Token", null, null), app(), "ne doit pas contenir d'espace");
        // Jamais vers un autre hote : URL absolue ou "//hote" refusees.
        refused(csrf("https://evil.test/csrf", null, "X-CSRF-Token", null, null), app(), "commençant par /");
        refused(csrf("//evil.test/csrf", null, "X-CSRF-Token", null, null), app(), "commençant par /");
        refused(csrf("/accounts/${accountId}/csrf", null, "X-CSRF-Token", null, null), app(), "chemin fixe");
    }

    @Test
    void tokenLocation_isRequiredAndCheckedForItsSource() {
        refused(csrf("/api/csrf", CsrfTokenSource.HEADER, null, null, null), app(), "en-tête de réponse qui contient le jeton");
        refused(csrf("/api/csrf", CsrfTokenSource.HEADER, "X CSRF", null, null), app(), "En-tête de réponse invalide");
        refused(csrf("/api/csrf", CsrfTokenSource.HEADER, "Set-Cookie:XSRF-TOKEN", null, null), app(), "choisissez la source « Cookie »");
        refused(csrf("/api/csrf", CsrfTokenSource.COOKIE, "XSRF TOKEN", null, null), app(), "Nom de cookie invalide");
        refused(csrf("/api/csrf", CsrfTokenSource.JSON, "token[", null, null), app(), "Chemin invalide");
        refused(csrf("/api/csrf", CsrfTokenSource.HTML, "input[name=", null, null), app(), "sélecteur CSS invalide");
    }

    @Test
    void headerName_neverAReservedOrAuthenticationHeader() {
        refused(csrf("/api/csrf", null, "X-CSRF-Token", "X CSRF", null), app(), "Nom d'en-tête invalide");
        refused(csrf("/api/csrf", null, "X-CSRF-Token", "Cookie", null), app(), "« Cookie » ne peut pas porter le jeton CSRF");
        // Cle API en en-tete : son en-tete reste a l'authentification.
        Application apiKey = app();
        authSupport.apply(new ApplicationAuthRequest(ApplicationAuthType.API_KEY, null, "X-Api-Key", "k-123", ApiKeyLocation.HEADER, null, null,
                null, null, null, null, null, "/api/secure"), apiKey, true);
        refused(csrf("/api/csrf", null, "X-CSRF-Token", "x-api-key", null), apiKey, "porte déjà l'authentification");
        // Connexion auto : en-tete du jeton de connexion (Authorization par defaut) refuse aussi.
        refused(csrf("/api/csrf", null, "X-CSRF-Token", "Authorization", null), loginApp(), "ne peut pas porter le jeton CSRF");
    }

    @Test
    void sharedScope_onlyWithAutomaticLoginOrOAuth2_checkedAgainWhenTheAuthenticationChanges() {
        refused(csrf("/api/csrf", null, "X-CSRF-Token", null, CsrfScope.SHARED), app(), "suit le jeton de la Connexion auto ou d'OAuth2");

        // OAuth2 Client Credentials : jeton partage, portee partagee acceptee.
        Application oauth = app();
        authSupport.apply(ApplicationAuthRequest.oauth2("/oauth/token", "demo", "s3cret", null, null, null), oauth, true);
        support.apply(csrf("/api/csrf", null, "X-CSRF-Token", null, CsrfScope.SHARED), oauth, true);
        assertThat(oauth.getCsrfScope()).isEqualTo(CsrfScope.SHARED);
        refused(csrf("/api/csrf", null, "X-CSRF-Token", "Authorization", null), oauth, "ne peut pas porter le jeton CSRF");

        Application app = loginApp();
        // Double-submit : le cookie est propre a chaque utilisateur virtuel.
        refused(csrf("/api/csrf", CsrfTokenSource.COOKIE, "XSRF-TOKEN", "X-XSRF-TOKEN", CsrfScope.SHARED), app,
                "suit les cookies de chaque utilisateur virtuel");
        support.apply(csrf("/api/csrf", null, "X-CSRF-Token", null, CsrfScope.SHARED), app, true);
        assertThat(app.getCsrfScope()).isEqualTo(CsrfScope.SHARED);

        // Mise a jour sans section CSRF mais authentification changee : la portee partagee n'a plus de session.
        authSupport.apply(new ApplicationAuthRequest(ApplicationAuthType.NONE, null, null, null, null, null, null, null, null, null, null, null),
                app, false);
        assertThatThrownBy(() -> support.apply(null, app, false)).hasMessageContaining("suit le jeton de la Connexion auto ou d'OAuth2");
    }

    @Test
    void launchCopy_carriesTheProtection_whateverTheAuthentication() {
        Application app = app();
        assertThat(authSupport.toSpec(app).csrf()).as("desactivee").isNull();

        support.apply(csrf("/api/csrf", CsrfTokenSource.COOKIE, "XSRF-TOKEN", "X-XSRF-TOKEN", null), app, true);
        assertThat(authSupport.toSpec(app).isNone()).isTrue();
        assertThat(authSupport.toSpec(app).csrf()).isEqualTo(new com.loadpilot.backend.service.auth.CsrfSpec("/api/csrf", CsrfTokenSource.COOKIE,
                "XSRF-TOKEN", "X-XSRF-TOKEN", CsrfMethods.WRITES, CsrfScope.VIRTUAL_USER));

        Application login = loginApp();
        support.apply(csrf("/api/csrf", null, "X-CSRF-Token", null, CsrfScope.SHARED), login, true);
        assertThat(authSupport.toSpec(login).type()).isEqualTo(ApplicationAuthType.LOGIN_TOKEN);
        assertThat(authSupport.toSpec(login).csrf().scope()).isEqualTo(CsrfScope.SHARED);
    }

    @Test
    void disabling_clearsEverything_andUpdateWithoutSection_keepsTheSettings() {
        Application app = app();
        support.apply(new ApplicationCsrfRequest(true, "/api/csrf", CsrfTokenSource.JSON, "$.token", "X-XSRF-TOKEN", CsrfMethods.ALL, null),
                app, true);
        support.apply(null, app, false);
        assertThat(app.getCsrfMethods()).isEqualTo(CsrfMethods.ALL);
        assertThat(app.getCsrfHeaderName()).isEqualTo("X-XSRF-TOKEN");

        support.apply(new ApplicationCsrfRequest(false, "/ignored", null, null, null, null, null), app, false);
        assertThat(ApplicationCsrfSupport.enabled(app)).isFalse();
        assertThat(app.getCsrfTokenSource()).isNull();
        assertThat(app.getCsrfTokenLocation()).isNull();
        assertThat(app.getCsrfHeaderName()).isNull();
        assertThat(app.getCsrfMethods()).isNull();
        assertThat(app.getCsrfScope()).isNull();
    }

    // ---- Mode Session ----

    private Application sessionApp() {
        Application app = app();
        authSupport.apply(new ApplicationAuthRequest(ApplicationAuthType.SESSION_LOGIN, null, null, null, null, null, null, "/login",
                "{\"username\":\"agent\"}", null, null, null, null, null, null, null, null, null), app, true);
        return app;
    }

    private static ApplicationCsrfRequest withLogin(CsrfScope scope) {
        return new ApplicationCsrfRequest(true, "/csrf", CsrfTokenSource.HEADER, "X-CSRF-TOKEN", "X-CSRF-TOKEN", null, scope, true);
    }

    @Test
    void protectedLogin_storedReturnedAndCopied_inSessionMode() {
        Application app = sessionApp();

        support.apply(withLogin(null), app, true);

        assertThat(app.getCsrfLogin()).isTrue();
        assertThat(support.toResponse(app).login()).isTrue();
        assertThat(ApplicationCsrfSupport.specOf(app).login()).isTrue();
        assertThat(authSupport.toSpec(app).csrf().login()).isTrue();
    }

    @Test
    void protectedLogin_refusedOutsideSessionMode_checkedAgainWhenTheAuthenticationChanges() {
        refused(withLogin(null), app(), ApplicationCsrfSupport.LOGIN_WITHOUT_SESSION_MESSAGE);
        refused(withLogin(null), loginApp(), ApplicationCsrfSupport.LOGIN_WITHOUT_SESSION_MESSAGE);

        Application app = sessionApp();
        support.apply(withLogin(null), app, true);
        authSupport.apply(new ApplicationAuthRequest(ApplicationAuthType.NONE, null, null, null, null, null, null, null, null, null, null,
                null), app, false);
        assertThatThrownBy(() -> support.apply(null, app, false)).hasMessage(ApplicationCsrfSupport.LOGIN_WITHOUT_SESSION_MESSAGE);
    }

    @Test
    void sessionMode_sharedScopeRefused_withItsOwnMessage() {
        refused(withLogin(CsrfScope.SHARED), sessionApp(), ApplicationCsrfSupport.SHARED_WITH_SESSION_MESSAGE);
        refused(csrf("/csrf", CsrfTokenSource.HEADER, "X-CSRF-TOKEN", null, CsrfScope.SHARED), sessionApp(),
                ApplicationCsrfSupport.SHARED_WITH_SESSION_MESSAGE);
    }

    @Test
    void protectedLogin_offByDefault_andClearedWhenDisabled() {
        Application app = sessionApp();
        support.apply(csrf("/csrf", CsrfTokenSource.HEADER, "X-CSRF-TOKEN", null, null), app, true);
        assertThat(app.getCsrfLogin()).isNull();
        assertThat(ApplicationCsrfSupport.specOf(app).login()).isFalse();

        support.apply(withLogin(null), app, false);
        support.apply(new ApplicationCsrfRequest(false, null, null, null, null, null, null), app, false);
        assertThat(app.getCsrfLogin()).isNull();
    }
}

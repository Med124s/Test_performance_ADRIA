package com.loadpilot.backend.service.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.loadpilot.backend.dto.request.ApplicationAuthRequest;
import com.loadpilot.backend.dto.response.ApplicationAuthResponse;
import com.loadpilot.backend.entity.Application;
import com.loadpilot.backend.enums.ApplicationAuthType;
import com.loadpilot.backend.enums.OAuthClientAuthMethod;
import com.loadpilot.backend.exception.LoadConfigurationException;
import org.junit.jupiter.api.Test;

/** OAuth2 Client Credentials : validation (memes messages que l'interface), secret conserve vers le meme serveur, vue sans secret. */
class ApplicationOAuthAuthTest {

    private final ApplicationAuthSupport support = new ApplicationAuthSupport(new ObjectMapper());

    private static ApplicationAuthRequest oauth(String tokenUrl, String clientId, String secret, String scope) {
        return ApplicationAuthRequest.oauth2(tokenUrl, clientId, secret, null, scope, null);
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
    void absoluteTokenUrl_basicByDefault_scopeNormalized_storedAndReturnedWithoutTheSecret() {
        Application app = saved(ApplicationAuthRequest.oauth2(" https://auth.exemple.fr/realms/demo/token ", " demo ", "Sup3r-s3cret",
                null, "  read \t write ", " /api/me "));

        ApplicationAuthConfig c = support.toSpec(app).config();
        assertThat(app.getAuthType()).isEqualTo(ApplicationAuthType.OAUTH2_CLIENT_CREDENTIALS);
        assertThat(c.tokenUrl()).isEqualTo("https://auth.exemple.fr/realms/demo/token");
        assertThat(c.clientId()).isEqualTo("demo");
        assertThat(c.clientSecret()).isEqualTo("Sup3r-s3cret");
        assertThat(c.clientAuthMethod()).isNull();
        assertThat(c.clientSecretPost()).isFalse();
        assertThat(c.scope()).isEqualTo("read write");
        assertThat(c.verificationPath()).isEqualTo("/api/me");

        ApplicationAuthResponse response = support.toResponse(app);
        assertThat(response.tokenUrl()).isEqualTo("https://auth.exemple.fr/realms/demo/token");
        assertThat(response.clientId()).isEqualTo("demo");
        assertThat(response.clientSecretConfigured()).isTrue();
        assertThat(response.scope()).isEqualTo("read write");
        assertThat(response.toString()).doesNotContain("Sup3r-s3cret");
        // Le jeton part dans Authorization : l'en-tete CSRF ne peut pas le reprendre.
        assertThat(support.authHeaderName(app)).isEqualTo("Authorization");
    }

    @Test
    void relativeTokenUrl_postMethod_noScope_noVerification() {
        Application app = saved(ApplicationAuthRequest.oauth2("/oauth/token", "demo", "s3cret", OAuthClientAuthMethod.CLIENT_SECRET_POST,
                " ", null));

        ApplicationAuthConfig c = support.toSpec(app).config();
        assertThat(c.tokenUrl()).isEqualTo("/oauth/token");
        assertThat(c.clientSecretPost()).isTrue();
        assertThat(c.scope()).isNull();
        assertThat(c.verificationPath()).isNull();
        assertThat(support.toResponse(app).clientAuthMethod()).isEqualTo(OAuthClientAuthMethod.CLIENT_SECRET_POST);
    }

    @Test
    void tokenUrl_rules() {
        rejected(oauth(" ", "demo", "s", null), "Indiquez le point de jeton (ex : https://auth.exemple.fr/oauth/token ou /oauth/token).");
        rejected(oauth("/oauth/ token", "demo", "s", null), "Le point de jeton ne doit pas contenir d'espace.");
        rejected(oauth("/realms/${realm}/token", "demo", "s", null),
                "Le point de jeton est une adresse fixe : les variables ${…} n'y sont pas acceptées.");
        rejected(oauth("oauth/token", "demo", "s", null), ApplicationAuthSupport.TOKEN_URL_MESSAGE);
        rejected(oauth("//auth.exemple.fr/token", "demo", "s", null), ApplicationAuthSupport.TOKEN_URL_MESSAGE);
        rejected(oauth("ftp://auth.exemple.fr/token", "demo", "s", null), ApplicationAuthSupport.TOKEN_URL_MESSAGE);
        rejected(oauth("https://user:pass@auth.exemple.fr/token", "demo", "s", null),
                "N'indiquez pas d'identifiants dans l'URL du point de jeton : utilisez l'identifiant et le secret du client.");
    }

    @Test
    void client_andScope_rules() {
        rejected(oauth("/oauth/token", " ", "s", null), "Indiquez l'identifiant du client (client_id).");
        rejected(oauth("/oauth/token", "demo", null, null), "Le secret du client est obligatoire.");
        rejected(oauth("/oauth/token", "demo", "s\nx", null), "Le secret du client ne doit pas contenir de retour à la ligne.");
        rejected(oauth("/oauth/token", "demo", "s", "read \"write\""), ApplicationAuthSupport.SCOPE_MESSAGE);
        rejected(oauth("/oauth/token", "demo", "s", "a\\b"), ApplicationAuthSupport.SCOPE_MESSAGE);
    }

    @Test
    void blankSecretOnUpdate_keptForTheSameServer_requiredForAnotherOne() {
        Application app = saved(oauth("https://auth.exemple.fr/token", "demo", "s3cret", null));

        support.apply(oauth("https://AUTH.exemple.fr:443/realms/autre/token", "demo2", "", "read"), app, false);
        assertThat(support.toSpec(app).config().clientSecret()).isEqualTo("s3cret");
        assertThat(support.toSpec(app).config().clientId()).isEqualTo("demo2");

        assertThatThrownBy(() -> support.apply(oauth("https://pirate.exemple.com/token", "demo2", null, null), app, false))
                .isInstanceOf(LoadConfigurationException.class).hasMessage(ApplicationAuthSupport.SECRET_FOR_NEW_SERVER_MESSAGE);
        assertThatThrownBy(() -> support.apply(oauth("/oauth/token", "demo2", null, null), app, false))
                .isInstanceOf(LoadConfigurationException.class).hasMessage(ApplicationAuthSupport.SECRET_FOR_NEW_SERVER_MESSAGE);

        support.apply(oauth("https://pirate.exemple.com/token", "demo2", "autre-secret", null), app, false);
        assertThat(support.toSpec(app).config().clientSecret()).isEqualTo("autre-secret");
    }

    @Test
    void origin_ofATokenUrl() {
        assertThat(ApplicationAuthSupport.origin("/oauth/token")).isEmpty();
        assertThat(ApplicationAuthSupport.origin("https://Auth.exemple.fr/a")).isEqualTo("https://auth.exemple.fr:443");
        assertThat(ApplicationAuthSupport.origin("http://auth.exemple.fr:8081/a")).isEqualTo("http://auth.exemple.fr:8081");
    }
}

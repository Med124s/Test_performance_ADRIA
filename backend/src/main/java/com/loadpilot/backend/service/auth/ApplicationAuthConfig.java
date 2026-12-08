package com.loadpilot.backend.service.auth;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.loadpilot.backend.enums.ApiKeyLocation;
import com.loadpilot.backend.enums.CaptureSource;
import com.loadpilot.backend.enums.LoginBodyFormat;
import com.loadpilot.backend.enums.OAuthClientAuthMethod;

/** Parametres d'authentification d'une application, stockes en JSON ; seuls les champs du type choisi sont renseignes. */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ApplicationAuthConfig(
        // BEARER_TOKEN
        String token,
        // API_KEY
        String apiKeyName,
        String apiKeyValue,
        ApiKeyLocation apiKeyLocation,
        // BASIC
        String username,
        String password,
        // LOGIN_TOKEN
        String loginPath,
        String loginBody,
        String tokenJsonPath,
        String tokenHeaderName,
        String tokenPrefix,
        /** Endpoint protege utilise par le test de connectivite. */
        String verificationPath,
        /** LOGIN_TOKEN : ou lire le jeton - JSON (defaut) = chemin dans le corps ; HEADER = nom d'en-tete de reponse (ou "Set-Cookie:NOM"). */
        CaptureSource tokenSource,
        // SESSION_LOGIN (avec loginPath, loginBody et verificationPath)
        /** Format du corps de connexion : JSON (defaut) ou formulaire. */
        LoginBodyFormat loginBodyFormat,
        /** Cookie que la connexion doit poser (ex : JSESSIONID) ; null = non verifie. */
        String sessionCookieName,
        /** Page vers laquelle l'application redirige une session expiree ; null = chemin de connexion. */
        String loginPagePath,
        /** true : nouvelle connexion a chaque iteration ; sinon la session est conservee d'une iteration a l'autre. */
        Boolean reloginEachIteration,
        // OAUTH2_CLIENT_CREDENTIALS (avec verificationPath, facultatif)
        /** Point de jeton : URL absolue (serveur d'autorisation) ou chemin de l'application. */
        String tokenUrl,
        String clientId,
        String clientSecret,
        /** null = CLIENT_SECRET_BASIC. */
        OAuthClientAuthMethod clientAuthMethod,
        /** Portee demandee (valeurs separees par des espaces) ; null = aucune. */
        String scope
) {

    public static final String DEFAULT_TOKEN_HEADER = "Authorization";
    public static final String DEFAULT_TOKEN_PREFIX = "Bearer ";

    public ApplicationAuthConfig(String token, String apiKeyName, String apiKeyValue, ApiKeyLocation apiKeyLocation,
            String username, String password, String loginPath, String loginBody, String tokenJsonPath,
            String tokenHeaderName, String tokenPrefix) {
        this(token, apiKeyName, apiKeyValue, apiKeyLocation, username, password, loginPath, loginBody, tokenJsonPath,
                tokenHeaderName, tokenPrefix, null, null);
    }

    public ApplicationAuthConfig(String token, String apiKeyName, String apiKeyValue, ApiKeyLocation apiKeyLocation,
            String username, String password, String loginPath, String loginBody, String tokenJsonPath,
            String tokenHeaderName, String tokenPrefix, String verificationPath) {
        this(token, apiKeyName, apiKeyValue, apiKeyLocation, username, password, loginPath, loginBody, tokenJsonPath,
                tokenHeaderName, tokenPrefix, verificationPath, null);
    }

    public ApplicationAuthConfig(String token, String apiKeyName, String apiKeyValue, ApiKeyLocation apiKeyLocation,
            String username, String password, String loginPath, String loginBody, String tokenJsonPath,
            String tokenHeaderName, String tokenPrefix, String verificationPath, CaptureSource tokenSource) {
        this(token, apiKeyName, apiKeyValue, apiKeyLocation, username, password, loginPath, loginBody, tokenJsonPath,
                tokenHeaderName, tokenPrefix, verificationPath, tokenSource, null, null, null, null);
    }

    public ApplicationAuthConfig(String token, String apiKeyName, String apiKeyValue, ApiKeyLocation apiKeyLocation,
            String username, String password, String loginPath, String loginBody, String tokenJsonPath,
            String tokenHeaderName, String tokenPrefix, String verificationPath, CaptureSource tokenSource,
            LoginBodyFormat loginBodyFormat, String sessionCookieName, String loginPagePath, Boolean reloginEachIteration) {
        this(token, apiKeyName, apiKeyValue, apiKeyLocation, username, password, loginPath, loginBody, tokenJsonPath,
                tokenHeaderName, tokenPrefix, verificationPath, tokenSource, loginBodyFormat, sessionCookieName, loginPagePath,
                reloginEachIteration, null, null, null, null, null);
    }

    /** OAuth2 Client Credentials. */
    public static ApplicationAuthConfig oauth2(String tokenUrl, String clientId, String clientSecret, OAuthClientAuthMethod method,
            String scope, String verificationPath) {
        return new ApplicationAuthConfig(null, null, null, null, null, null, null, null, null, null, null, verificationPath, null,
                null, null, null, null, tokenUrl, clientId, clientSecret, method, scope);
    }

    public static ApplicationAuthConfig empty() {
        return new ApplicationAuthConfig(null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    public ApplicationAuthConfig withVerificationPath(String path) {
        return new ApplicationAuthConfig(token, apiKeyName, apiKeyValue, apiKeyLocation, username, password, loginPath,
                loginBody, tokenJsonPath, tokenHeaderName, tokenPrefix, path, tokenSource, loginBodyFormat, sessionCookieName,
                loginPagePath, reloginEachIteration, tokenUrl, clientId, clientSecret, clientAuthMethod, scope);
    }

    /** OAuth2 : client_id et client_secret dans le corps plutot que dans l'en-tete Basic. */
    public boolean clientSecretPost() {
        return clientAuthMethod == OAuthClientAuthMethod.CLIENT_SECRET_POST;
    }

    /** Jeton lu dans un en-tete de reponse plutot que dans le corps. */
    public boolean tokenFromHeader() {
        return tokenSource == CaptureSource.HEADER;
    }
}

package com.loadpilot.backend.service.auth;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.loadpilot.backend.dto.request.ApplicationAuthRequest;
import com.loadpilot.backend.dto.response.ApplicationAuthResponse;
import com.loadpilot.backend.entity.Application;
import com.loadpilot.backend.enums.ApiKeyLocation;
import com.loadpilot.backend.enums.ApplicationAuthType;
import com.loadpilot.backend.enums.CaptureSource;
import com.loadpilot.backend.enums.LoginBodyFormat;
import com.loadpilot.backend.exception.LoadConfigurationException;
import com.loadpilot.backend.service.execution.ApplicationAuthenticator;
import com.loadpilot.backend.service.execution.ResolvedAuth;
import com.loadpilot.backend.service.validation.StepRules;
import java.util.regex.Pattern;
import org.mapstruct.Named;
import org.springframework.stereotype.Component;

/** Authentification d'une application : validation, conservation des secrets, (de)serialisation, vue sans secret et resolution. */
@Component
public class ApplicationAuthSupport {

    /** Nom d'en-tete HTTP valide (token RFC 7230). */
    static final Pattern HEADER_NAME = Pattern.compile("^[!#$%&'*+.^_`|~0-9A-Za-z-]+$");
    /** Nom de parametre de requete : ni espace ni separateur d'URL. */
    private static final Pattern QUERY_NAME = Pattern.compile("^[^\\s&=?#]+$");
    /** Sous-ensemble supporte par JsonPathExtractor : segments separes par des points, index de tableau [n] optionnels. */
    static final Pattern JSON_PATH = Pattern.compile(
            "^(\\$\\.?)?(?:[A-Za-z0-9_-]+|\\[\\d{1,9}])(?:\\[\\d{1,9}])*(\\.[A-Za-z0-9_-]+(?:\\[\\d{1,9}])*)*$");
    private static final Pattern WHITESPACE = Pattern.compile("\\s");
    private static final Pattern LINE_BREAK = Pattern.compile("[\\r\\n\\x00]");
    static final String FORM_BODY_MESSAGE = "Pour un formulaire, indiquez un objet JSON aux valeurs simples (ex : {\"username\": \"…\"}).";
    static final String LOGIN_PAGE_MESSAGE = "La page de connexion est un chemin de l'application, commençant par / (ex : /login).";

    private final ObjectMapper objectMapper;
    private final ApplicationAuthenticator authenticator;

    public ApplicationAuthSupport(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.authenticator = new ApplicationAuthenticator(objectMapper);
    }

    /** Applique {@code request} a {@code application} ; null : NONE a la creation, inchange a la mise a jour. */
    public void apply(ApplicationAuthRequest request, Application application, boolean creating) {
        if (request == null) {
            if (creating) {
                application.setAuthType(ApplicationAuthType.NONE);
                application.setAuthConfig(null);
            }
            return;
        }
        ApplicationAuthType type = request.type();
        if (type == ApplicationAuthType.NONE) {
            application.setAuthType(ApplicationAuthType.NONE);
            application.setAuthConfig(null);
            return;
        }
        ApplicationAuthConfig previous = type == application.getAuthType() ? read(application.getAuthConfig()) : ApplicationAuthConfig.empty();

        // Memes regles et messages que validateAuthForm (ApplicationAuthFields.tsx).
        ApplicationAuthConfig config = switch (type) {
            case BEARER_TOKEN -> {
                String token = keep(request.token(), previous.token());
                require(token, "Le jeton est obligatoire.");
                requireSingleLine(token, "Le jeton ne doit pas contenir de retour à la ligne.");
                yield new ApplicationAuthConfig(token.trim(), null, null, null, null, null, null, null, null, null, null);
            }
            case API_KEY -> {
                String name = trim(request.apiKeyName());
                ApiKeyLocation location = request.apiKeyLocation() != null ? request.apiKeyLocation() : ApiKeyLocation.HEADER;
                require(name, "Indiquez le nom de la clé (ex : X-API-Key).");
                if (location == ApiKeyLocation.HEADER && !HEADER_NAME.matcher(name).matches()) {
                    throw new LoadConfigurationException("Nom d'en-tête invalide (lettres, chiffres et - uniquement).");
                }
                if (location == ApiKeyLocation.QUERY && !QUERY_NAME.matcher(name).matches()) {
                    throw new LoadConfigurationException("Nom de paramètre invalide (pas d'espace ni de & = ? #).");
                }
                String value = keep(request.apiKeyValue(), previous.apiKeyValue());
                require(value, "La valeur de la clé est obligatoire.");
                requireSingleLine(value, "La clé ne doit pas contenir de retour à la ligne.");
                yield new ApplicationAuthConfig(null, name, value.trim(), location, null, null, null, null, null, null, null);
            }
            case BASIC -> {
                String username = trim(request.username());
                require(username, "Le nom d'utilisateur est obligatoire.");
                if (username.contains(":")) {
                    throw new LoadConfigurationException("Le nom d'utilisateur ne doit pas contenir « : ».");
                }
                requireSingleLine(username, "Le nom d'utilisateur ne doit pas contenir de retour à la ligne.");
                String password = keep(request.password(), previous.password());
                require(password, "Le mot de passe est obligatoire.");
                yield new ApplicationAuthConfig(null, null, null, null, username, password, null, null, null, null, null);
            }
            case LOGIN_TOKEN -> {
                String loginPath = trim(request.loginPath());
                require(loginPath, "Indiquez l'endpoint de connexion (ex : /api/auth/login).");
                if (WHITESPACE.matcher(loginPath).find()) {
                    throw new LoadConfigurationException("Le chemin ne doit pas contenir d'espace.");
                }
                if (notBlank(request.loginBody()) && !isJson(request.loginBody())) {
                    throw new LoadConfigurationException("Le corps doit être un JSON valide.");
                }
                String loginBody = keep(request.loginBody(), previous.loginBody());
                require(loginBody, "Indiquez les identifiants envoyés (JSON).");
                // Source du jeton : corps JSON (defaut) ou en-tete de reponse.
                if (request.tokenSource() == CaptureSource.HTML) {
                    throw new LoadConfigurationException("La connexion automatique ne lit pas le jeton dans une page HTML : "
                            + "pour un formulaire de connexion, faites de la connexion une étape du scénario.");
                }
                CaptureSource tokenSource = request.tokenSource() == CaptureSource.HEADER ? CaptureSource.HEADER : null;
                String tokenJsonPath = trim(request.tokenJsonPath());
                if (tokenSource == CaptureSource.HEADER) {
                    require(tokenJsonPath, "Indiquez l'en-tête qui contient le jeton (ex : X-Auth-Token).");
                    String problem = StepRules.headerCaptureProblem(tokenJsonPath);
                    if (problem != null) {
                        throw new LoadConfigurationException("Jeton : " + problem + ".");
                    }
                } else {
                    require(tokenJsonPath, "Indiquez où lire le jeton (ex : $.token).");
                    if (!JSON_PATH.matcher(tokenJsonPath).matches()) {
                        throw new LoadConfigurationException("Chemin invalide (ex : $.token ou $.data.accessToken).");
                    }
                }
                String headerName = trim(request.tokenHeaderName());
                if (headerName == null) headerName = ApplicationAuthConfig.DEFAULT_TOKEN_HEADER;
                if (!HEADER_NAME.matcher(headerName).matches()) {
                    throw new LoadConfigurationException("Nom d'en-tête invalide (lettres, chiffres et - uniquement).");
                }
                // null = prefixe par defaut "Bearer " ; "" = jeton envoye brut.
                String prefix = request.tokenPrefix();
                if (prefix != null) requireSingleLine(prefix, "Le préfixe ne doit pas contenir de retour à la ligne.");
                yield new ApplicationAuthConfig(null, null, null, null, null, null, loginPath, loginBody, tokenJsonPath, headerName, prefix,
                        null, tokenSource);
            }
            case SESSION_LOGIN -> {
                String loginPath = trim(request.loginPath());
                require(loginPath, "Indiquez l'endpoint de connexion (ex : /api/auth/login).");
                if (WHITESPACE.matcher(loginPath).find()) {
                    throw new LoadConfigurationException("Le chemin ne doit pas contenir d'espace.");
                }
                LoginBodyFormat format = request.loginBodyFormat() == LoginBodyFormat.FORM ? LoginBodyFormat.FORM : null;
                if (notBlank(request.loginBody()) && !isJson(request.loginBody())) {
                    throw new LoadConfigurationException("Le corps doit être un JSON valide.");
                }
                String loginBody = keep(request.loginBody(), previous.loginBody());
                require(loginBody, "Indiquez les identifiants envoyés (JSON).");
                // Formulaire : champs d'un objet JSON, valeurs simples (corps conserve compris).
                if (format == LoginBodyFormat.FORM && !isFlatObject(loginBody)) {
                    throw new LoadConfigurationException(FORM_BODY_MESSAGE);
                }
                String cookieName = trim(request.sessionCookieName());
                if (cookieName != null && !HEADER_NAME.matcher(cookieName).matches()) {
                    throw new LoadConfigurationException("Nom de cookie invalide (ex : JSESSIONID).");
                }
                String loginPagePath = trim(request.loginPagePath());
                if (loginPagePath != null && (!loginPagePath.startsWith("/") || WHITESPACE.matcher(loginPagePath).find()
                        || loginPagePath.contains("${"))) {
                    throw new LoadConfigurationException(LOGIN_PAGE_MESSAGE);
                }
                // Endpoint de verification facultatif (test de connexion, avec les cookies de la session).
                String verificationPath = trim(request.verificationPath());
                if (verificationPath != null && WHITESPACE.matcher(verificationPath).find()) {
                    throw new LoadConfigurationException("L'endpoint de vérification ne doit pas contenir d'espace.");
                }
                yield new ApplicationAuthConfig(null, null, null, null, null, null, loginPath, loginBody, null, null, null,
                        verificationPath, null, format, cookieName, loginPagePath,
                        Boolean.TRUE.equals(request.reloginEachIteration()) ? Boolean.TRUE : null);
            }
            case NONE -> throw new IllegalStateException("NONE traite plus haut.");
        };
        if (type == ApplicationAuthType.BEARER_TOKEN || type == ApplicationAuthType.API_KEY
                || type == ApplicationAuthType.BASIC) {
            String verificationPath = trim(request.verificationPath());
            require(verificationPath, "Indiquez l'endpoint de vérification (ex : /api/account/balance).");
            if (WHITESPACE.matcher(verificationPath).find()) {
                throw new LoadConfigurationException("L'endpoint de vérification ne doit pas contenir d'espace.");
            }
            config = config.withVerificationPath(verificationPath);
        }
        application.setAuthType(type);
        application.setAuthConfig(write(config));
    }

    /** Vue sans secret. */
    @Named("applicationAuthResponse")
    public ApplicationAuthResponse toResponse(Application application) {
        ApplicationAuthType type = application.getAuthType() != null ? application.getAuthType() : ApplicationAuthType.NONE;
        ApplicationAuthConfig c = read(application.getAuthConfig());
        return new ApplicationAuthResponse(
                type,
                c.apiKeyName(),
                c.apiKeyLocation(),
                c.username(),
                c.loginPath(),
                c.tokenJsonPath(),
                c.tokenSource(),
                c.tokenHeaderName(),
                c.tokenPrefix(),
                c.verificationPath(),
                notBlank(c.token()),
                notBlank(c.apiKeyValue()),
                notBlank(c.password()),
                notBlank(c.loginBody()),
                c.loginBodyFormat(),
                c.sessionCookieName(),
                c.loginPagePath(),
                Boolean.TRUE.equals(c.reloginEachIteration()));
    }

    /** Authentification et protection CSRF de l'application, pour une execution ou un test. */
    public ApplicationAuthSpec toSpec(Application application) {
        CsrfSpec csrf = ApplicationCsrfSupport.specOf(application);
        if (application.getAuthType() == null || application.getAuthType() == ApplicationAuthType.NONE) {
            return ApplicationAuthSpec.none().withCsrf(csrf);
        }
        return new ApplicationAuthSpec(application.getAuthType(), read(application.getAuthConfig()), csrf);
    }

    /** En-tete qui porte l'authentification de l'application (null : aucune, ou cle API en parametre d'URL). */
    String authHeaderName(Application application) {
        if (application.getAuthType() == null) return null;
        ApplicationAuthConfig c = read(application.getAuthConfig());
        return switch (application.getAuthType()) {
            case BEARER_TOKEN, BASIC -> "Authorization";
            case API_KEY -> c.apiKeyLocation() == ApiKeyLocation.QUERY ? null : c.apiKeyName();
            case LOGIN_TOKEN -> c.tokenHeaderName() == null || c.tokenHeaderName().isBlank()
                    ? ApplicationAuthConfig.DEFAULT_TOKEN_HEADER : c.tokenHeaderName();
            case SESSION_LOGIN, NONE -> null;
        };
    }

    /** Resout l'authentification (connexion comprise pour LOGIN_TOKEN ; mode Session : aucune, chaque VU se connecte). */
    public ResolvedAuth resolve(Application application, long timeoutSeconds) {
        return authenticator.authenticate(toSpec(application), application.getUrl(), timeoutSeconds,
                com.loadpilot.backend.service.http.NetworkProfile.of(application));
    }

    private ApplicationAuthConfig read(String json) {
        if (json == null || json.isBlank()) return ApplicationAuthConfig.empty();
        try {
            return objectMapper.readValue(json, ApplicationAuthConfig.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Configuration d'authentification illisible.");
        }
    }

    private String write(ApplicationAuthConfig config) {
        try {
            return objectMapper.writeValueAsString(config);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Configuration d'authentification non serialisable.");
        }
    }

    private static String keep(String submitted, String previous) {
        return notBlank(submitted) ? submitted : previous;
    }

    private static String trim(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static void require(String value, String message) {
        if (!notBlank(value)) throw new LoadConfigurationException(message);
    }

    private static void requireSingleLine(String value, String message) {
        if (LINE_BREAK.matcher(value).find()) throw new LoadConfigurationException(message);
    }

    /** Objet JSON dont aucune valeur n'est un objet ou un tableau (champs d'un formulaire). */
    private boolean isFlatObject(String value) {
        try {
            com.fasterxml.jackson.databind.JsonNode node = objectMapper.readTree(value);
            if (node == null || !node.isObject()) return false;
            for (com.fasterxml.jackson.databind.JsonNode field : node) {
                if (field.isContainerNode()) return false;
            }
            return true;
        } catch (JsonProcessingException e) {
            return false;
        }
    }

    private boolean isJson(String value) {
        try {
            objectMapper.readTree(value);
            return true;
        } catch (JsonProcessingException e) {
            return false;
        }
    }
}

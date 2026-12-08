package com.loadpilot.backend.service.auth;

import com.loadpilot.backend.dto.request.ApplicationCsrfRequest;
import com.loadpilot.backend.dto.response.ApplicationCsrfResponse;
import com.loadpilot.backend.entity.Application;
import com.loadpilot.backend.enums.ApplicationAuthType;
import com.loadpilot.backend.enums.CsrfMethods;
import com.loadpilot.backend.enums.CsrfScope;
import com.loadpilot.backend.enums.CsrfTokenSource;
import com.loadpilot.backend.exception.LoadConfigurationException;
import com.loadpilot.backend.service.execution.HtmlExtractor;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.mapstruct.Named;
import org.springframework.stereotype.Component;

/**
 * Protection CSRF d'une application, independante du type d'authentification : validation et enregistrement de la
 * saisie, vue (aucun secret). Le jeton est recupere par GET sur un chemin fixe de l'application, lu dans un en-tete, un
 * cookie, le JSON ou le HTML de la reponse, puis envoye dans un en-tete des requetes concernees.
 */
@Component
public class ApplicationCsrfSupport {

    public static final String DEFAULT_HEADER_NAME = "X-CSRF-Token";
    /** En-tetes geres par le client HTTP, l'authentification ou les cookies : jamais porteurs du jeton. */
    private static final Set<String> RESERVED_HEADERS = Set.of("authorization", "proxy-authorization", "cookie", "set-cookie", "host",
            "content-length", "content-type", "transfer-encoding", "connection");
    private static final Pattern WHITESPACE = Pattern.compile("\\s");
    static final String SHARED_WITH_SESSION_MESSAGE = "En mode Session, chaque utilisateur virtuel a sa propre session : "
            + "choisissez la portée « par utilisateur virtuel » pour le jeton CSRF.";
    static final String LOGIN_WITHOUT_SESSION_MESSAGE = "Le jeton CSRF n'est envoyé à la connexion qu'en mode Session : "
            + "choisissez Session comme authentification, ou décochez « Envoyer aussi le jeton à la connexion ».";

    private final ApplicationAuthSupport authSupport;

    public ApplicationCsrfSupport(ApplicationAuthSupport authSupport) {
        this.authSupport = authSupport;
    }

    /**
     * Applique la saisie, apres l'authentification (la portee partagee et l'en-tete en dependent). null : desactivee a la
     * creation ; a la mise a jour, inchangee mais verifiee de nouveau contre l'authentification enregistree.
     */
    public void apply(ApplicationCsrfRequest request, Application application, boolean creating) {
        if (request == null) {
            if (creating) disable(application);
            else if (enabled(application)) {
                checkAgainstAuth(application.getCsrfScope(), application.getCsrfHeaderName(), Boolean.TRUE.equals(application.getCsrfLogin()),
                        application);
            }
            return;
        }
        if (!request.enabled()) {
            disable(application);
            return;
        }

        // Memes regles et messages que la validation du formulaire (ApplicationCsrfFields.tsx).
        String fetchPath = trim(request.fetchPath());
        require(fetchPath, "Indiquez l'endpoint qui fournit le jeton CSRF (ex : /api/csrf).");
        if (WHITESPACE.matcher(fetchPath).find()) {
            throw new LoadConfigurationException("L'endpoint du jeton CSRF ne doit pas contenir d'espace.");
        }
        // Chemin de l'application uniquement : jamais d'URL absolue ni "//hote", le jeton ne part pas ailleurs.
        if (!fetchPath.startsWith("/") || fetchPath.startsWith("//")) {
            throw new LoadConfigurationException("L'endpoint du jeton CSRF est un chemin de l'application, commençant par / (ex : /api/csrf).");
        }
        if (fetchPath.contains("${")) {
            throw new LoadConfigurationException("L'endpoint du jeton CSRF est un chemin fixe : les variables ${…} n'y sont pas acceptées.");
        }

        CsrfTokenSource source = request.tokenSource() != null ? request.tokenSource() : CsrfTokenSource.HEADER;
        String location = trim(request.tokenLocation());
        validateLocation(source, location);

        String headerName = trim(request.headerName());
        if (headerName == null) headerName = DEFAULT_HEADER_NAME;
        if (!ApplicationAuthSupport.HEADER_NAME.matcher(headerName).matches()) {
            throw new LoadConfigurationException("Nom d'en-tête invalide (lettres, chiffres et - uniquement).");
        }
        if (RESERVED_HEADERS.contains(headerName.toLowerCase(Locale.ROOT))) {
            throw new LoadConfigurationException("L'en-tête « " + headerName + " » ne peut pas porter le jeton CSRF : "
                    + "choisissez un en-tête dédié (ex : X-CSRF-Token).");
        }
        CsrfScope scope = request.scope() != null ? request.scope() : CsrfScope.VIRTUAL_USER;
        // Double-submit : le serveur compare l'en-tete au cookie de chaque utilisateur virtuel, un jeton partage n'y serait pas.
        if (scope == CsrfScope.SHARED && source == CsrfTokenSource.COOKIE) {
            throw new LoadConfigurationException("Un jeton CSRF lu dans un cookie suit les cookies de chaque utilisateur virtuel : "
                    + "choisissez la portée « par utilisateur virtuel ».");
        }
        boolean login = Boolean.TRUE.equals(request.login());
        checkAgainstAuth(scope, headerName, login, application);

        application.setCsrfFetchPath(fetchPath);
        application.setCsrfTokenSource(source);
        application.setCsrfTokenLocation(location);
        application.setCsrfHeaderName(headerName);
        application.setCsrfMethods(request.methods() != null ? request.methods() : CsrfMethods.WRITES);
        application.setCsrfScope(scope);
        application.setCsrfLogin(login ? Boolean.TRUE : null);
    }

    @Named("applicationCsrfResponse")
    public ApplicationCsrfResponse toResponse(Application application) {
        if (!enabled(application)) return new ApplicationCsrfResponse(false, null, null, null, null, null, null, false);
        return new ApplicationCsrfResponse(true, application.getCsrfFetchPath(), application.getCsrfTokenSource(),
                application.getCsrfTokenLocation(), application.getCsrfHeaderName(), application.getCsrfMethods(),
                application.getCsrfScope(), Boolean.TRUE.equals(application.getCsrfLogin()));
    }

    /** Protection a appliquer aux requetes ; null si desactivee. */
    public static CsrfSpec specOf(Application application) {
        if (!enabled(application)) return null;
        return new CsrfSpec(application.getCsrfFetchPath(),
                application.getCsrfTokenSource() != null ? application.getCsrfTokenSource() : CsrfTokenSource.HEADER,
                application.getCsrfTokenLocation(),
                application.getCsrfHeaderName() != null ? application.getCsrfHeaderName() : DEFAULT_HEADER_NAME,
                application.getCsrfMethods() != null ? application.getCsrfMethods() : CsrfMethods.WRITES,
                application.getCsrfScope() != null ? application.getCsrfScope() : CsrfScope.VIRTUAL_USER,
                Boolean.TRUE.equals(application.getCsrfLogin()));
    }

    public static boolean enabled(Application application) {
        return application.getCsrfFetchPath() != null;
    }

    private static void validateLocation(CsrfTokenSource source, String location) {
        switch (source) {
            case HEADER -> {
                require(location, "Indiquez l'en-tête de réponse qui contient le jeton CSRF (ex : X-CSRF-Token).");
                if (location.equalsIgnoreCase("Set-Cookie") || location.toLowerCase(Locale.ROOT).startsWith("set-cookie:")) {
                    throw new LoadConfigurationException("Pour un jeton posé en cookie, choisissez la source « Cookie ».");
                }
                if (!ApplicationAuthSupport.HEADER_NAME.matcher(location).matches()) {
                    throw new LoadConfigurationException("En-tête de réponse invalide (lettres, chiffres et - uniquement, ex : X-CSRF-Token).");
                }
            }
            case COOKIE -> {
                require(location, "Indiquez le cookie qui contient le jeton CSRF (ex : XSRF-TOKEN).");
                if (!ApplicationAuthSupport.HEADER_NAME.matcher(location).matches()) {
                    throw new LoadConfigurationException("Nom de cookie invalide (ex : XSRF-TOKEN).");
                }
            }
            case JSON -> {
                require(location, "Indiquez où lire le jeton CSRF dans le JSON (ex : $.token).");
                if (!ApplicationAuthSupport.JSON_PATH.matcher(location).matches()) {
                    throw new LoadConfigurationException("Chemin invalide (ex : $.token ou $.data.csrfToken).");
                }
            }
            case HTML -> {
                require(location, "Indiquez le sélecteur CSS du jeton CSRF (ex : meta[name=_csrf]::attr(content)).");
                String problem = HtmlExtractor.specProblem(location);
                if (problem != null) throw new LoadConfigurationException("Jeton CSRF : " + problem + ".");
            }
        }
    }

    /**
     * Portee partagee : seulement avec la Connexion auto ou OAuth2 (jeton partage) ; connexion protegee : seulement en mode
     * Session ; l'en-tete du jeton ne doit pas etre celui de l'authentification.
     */
    private void checkAgainstAuth(CsrfScope scope, String headerName, boolean login, Application application) {
        if (scope == CsrfScope.SHARED && application.getAuthType() == ApplicationAuthType.SESSION_LOGIN) {
            throw new LoadConfigurationException(SHARED_WITH_SESSION_MESSAGE);
        }
        if (scope == CsrfScope.SHARED && application.getAuthType() != ApplicationAuthType.LOGIN_TOKEN
                && application.getAuthType() != ApplicationAuthType.OAUTH2_CLIENT_CREDENTIALS) {
            throw new LoadConfigurationException("La portée « partagée » du jeton CSRF suit le jeton de la Connexion auto ou d'OAuth2 : "
                    + "choisissez l'une de ces authentifications, ou la portée « par utilisateur virtuel ».");
        }
        if (login && application.getAuthType() != ApplicationAuthType.SESSION_LOGIN) {
            throw new LoadConfigurationException(LOGIN_WITHOUT_SESSION_MESSAGE);
        }
        String authHeader = authSupport.authHeaderName(application);
        if (authHeader != null && headerName != null && authHeader.equalsIgnoreCase(headerName)) {
            throw new LoadConfigurationException("L'en-tête « " + headerName + " » porte déjà l'authentification de l'application : "
                    + "choisissez un autre en-tête pour le jeton CSRF.");
        }
    }

    private static void disable(Application application) {
        application.setCsrfFetchPath(null);
        application.setCsrfTokenSource(null);
        application.setCsrfTokenLocation(null);
        application.setCsrfHeaderName(null);
        application.setCsrfMethods(null);
        application.setCsrfScope(null);
        application.setCsrfLogin(null);
    }

    private static String trim(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static void require(String value, String message) {
        if (value == null || value.isBlank()) throw new LoadConfigurationException(message);
    }
}

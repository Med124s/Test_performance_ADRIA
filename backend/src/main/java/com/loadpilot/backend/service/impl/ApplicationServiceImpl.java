package com.loadpilot.backend.service.impl;

import com.loadpilot.backend.specification.ApplicationSpecifications;
import com.loadpilot.backend.dto.response.PagedResponse;
import com.loadpilot.backend.dto.request.ApplicationRequest;
import com.loadpilot.backend.dto.response.ApplicationResponse;
import com.loadpilot.backend.dto.response.ApplicationTestResponse;
import com.loadpilot.backend.entity.AppUser;
import com.loadpilot.backend.entity.Application;
import com.loadpilot.backend.enums.ApplicationAuthType;
import com.loadpilot.backend.enums.ApplicationStatus;
import com.loadpilot.backend.enums.AuditAction;
import com.loadpilot.backend.enums.AuditModule;
import com.loadpilot.backend.enums.AuditResult;
import com.loadpilot.backend.exception.ConflictException;
import com.loadpilot.backend.exception.ResourceNotFoundException;
import com.loadpilot.backend.mapper.ApplicationMapper;
import com.loadpilot.backend.repository.ApplicationRepository;
import com.loadpilot.backend.repository.ScenarioRepository;
import com.loadpilot.backend.security.CurrentUser;
import com.loadpilot.backend.service.AppUserSyncService;
import com.loadpilot.backend.service.ApplicationService;
import com.loadpilot.backend.service.AuditLogService;
import com.loadpilot.backend.service.auth.ApplicationAuthSpec;
import com.loadpilot.backend.service.auth.ApplicationAuthSupport;
import com.loadpilot.backend.service.execution.ApplicationAuthenticationException;
import com.loadpilot.backend.service.execution.SessionLogin;
import com.loadpilot.backend.service.execution.ResolvedAuth;
import com.loadpilot.backend.service.execution.UrlResolver;
import com.loadpilot.backend.service.http.HttpAvailabilityChecker;
import com.loadpilot.backend.service.http.HttpAvailabilityResult;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.loadpilot.backend.service.audit.AuditEvent;
import com.loadpilot.backend.service.audit.AuditSnapshots;
import com.loadpilot.backend.service.audit.AuditTargetType;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Gestion des applications testees et de leur test de connectivite. */
@Service
@RequiredArgsConstructor
public class ApplicationServiceImpl implements ApplicationService {

    private final ApplicationRepository applicationRepository;
    private final ScenarioRepository scenarioRepository;
    private final ApplicationMapper applicationMapper;
    private final AppUserSyncService appUserSyncService;
    private final HttpAvailabilityChecker availabilityChecker;
    private final AuditLogService auditLogService;
    private final ApplicationAuthSupport authSupport;
    private final DeletionServiceImpl deletionService;
    private final com.loadpilot.backend.service.monitoring.MonitoringSupport monitoringSupport;
    private final com.loadpilot.backend.service.monitoring.ResourceMonitor resourceMonitor;
    private final com.loadpilot.backend.service.http.NetworkSupport networkSupport;
    private final com.loadpilot.backend.service.auth.ApplicationCsrfSupport csrfSupport;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    @Value("${app.availability.timeout-seconds:5}")
    private long timeoutSeconds;

    @Override
    @Transactional
    public ApplicationResponse create(ApplicationRequest request, CurrentUser currentUser) {
        try {
            AppUser createdBy = appUserSyncService.sync(currentUser);

            Application application = applicationMapper.toEntity(request);
            application.setCreatedBy(createdBy);
            authSupport.apply(request.auth(), application, true);
            monitoringSupport.apply(request.monitoring(), application);
            // Reseau non precise : « Aucun proxy » pour une nouvelle application (voir NetworkSupport.applyOnCreate).
            networkSupport.applyOnCreate(request.network(), application);
            // Protection CSRF apres l'authentification : la portee partagee et l'en-tete en dependent.
            csrfSupport.apply(request.csrf(), application, true);

            // saveAndFlush : createdAt / updatedAt sont renseignes au flush.
            Application saved = applicationRepository.saveAndFlush(application);
            auditLogService.record(AuditEvent.of(AuditAction.CREATE, AuditModule.APPLICATION)
                    .target(AuditTargetType.APPLICATION, saved.getId(), saved.getName())
                    .diff(Map.of(), AuditSnapshots.of(saved))
                    .description("Application créée"));
            return applicationMapper.toResponse(saved);
        } catch (RuntimeException e) {
            auditLogService.record(AuditEvent.of(AuditAction.CREATE, AuditModule.APPLICATION)
                    .target(AuditTargetType.APPLICATION, null, request.name())
                    .description("Création refusée").failed(e));
            throw e;
        }
    }

    @Override
    @Transactional(readOnly = true)
    public ApplicationResponse getById(UUID id) {
        return applicationMapper.toResponse(findOrThrow(id));
    }

    @Override
    @Transactional(readOnly = true)
    public List<ApplicationResponse> list(boolean archived) {
        List<Application> applications = applicationRepository.findByArchived(archived, Sort.by(Sort.Direction.DESC, "createdAt"));
        return applicationMapper.toResponseList(applications);
    }

    /** Champs de tri autorises. */
    private static final java.util.Set<String> SORTABLE = java.util.Set.of("name", "url", "status", "createdAt", "updatedAt");

    @Override
    @Transactional(readOnly = true)
    public PagedResponse<ApplicationResponse> page(int page, int size, String sort, String search, String status, boolean archived) {
        int safeSize = Math.max(5, Math.min(100, size));
        int safePage = Math.max(0, page);
        org.springframework.data.domain.Page<Application> result = applicationRepository.findAll(
                ApplicationSpecifications.matching(search, parseStatusFilter(status), archived),
                org.springframework.data.domain.PageRequest.of(safePage, safeSize, parseSort(sort)));
        return new PagedResponse<>(applicationMapper.toResponseList(result.getContent()), result.getNumber(),
                result.getSize(), result.getTotalElements(), result.getTotalPages());
    }

    private static Sort parseSort(String sort) {
        if (sort == null || sort.isBlank()) return Sort.by(Sort.Direction.DESC, "createdAt");
        String[] parts = sort.split(",");
        String field = parts[0].trim();
        if (!SORTABLE.contains(field)) {
            throw new com.loadpilot.backend.exception.LoadConfigurationException(
                    "Tri non autorisé : " + field + " (champs possibles : name, url, status, createdAt, updatedAt).");
        }
        Sort.Direction direction = parts.length > 1 && parts[1].trim().equalsIgnoreCase("desc") ? Sort.Direction.DESC : Sort.Direction.ASC;
        // Tri secondaire stable d'une page a l'autre.
        return Sort.by(direction, field).and(Sort.by(Sort.Direction.ASC, "id"));
    }

    /** "UNTESTED" = jamais testee (status null) ; vide = tous les status. */
    private static ApplicationSpecifications.StatusFilter parseStatusFilter(String status) {
        if (status == null || status.isBlank()) return ApplicationSpecifications.StatusFilter.any();
        if (status.equalsIgnoreCase("UNTESTED")) return ApplicationSpecifications.StatusFilter.untested();
        try {
            return ApplicationSpecifications.StatusFilter.of(ApplicationStatus.valueOf(status.toUpperCase()));
        } catch (IllegalArgumentException e) {
            throw new com.loadpilot.backend.exception.LoadConfigurationException(
                    "Statut inconnu : " + status + " (CONNECTED, FAILED, ERROR ou UNTESTED).");
        }
    }

    @Override
    @Transactional
    public ApplicationResponse update(UUID id, ApplicationRequest request) {
        try {
            Application application = findOrThrow(id);
            Map<String, Object> before = AuditSnapshots.of(application);
            String authBefore = application.getAuthConfig();
            applicationMapper.updateEntityFromRequest(request, application);
            authSupport.apply(request.auth(), application, false);
            monitoringSupport.apply(request.monitoring(), application);
            networkSupport.apply(request.network(), application);
            csrfSupport.apply(request.csrf(), application, false);
            // Toute modification invalide le resultat du dernier test.
            application.setStatus(null);
            application.setStatusMessage(null);
            application.setStatusCheckedAt(null);
            Application saved = applicationRepository.saveAndFlush(application);
            AuditEvent audit = AuditEvent.of(AuditAction.UPDATE, AuditModule.APPLICATION)
                    .target(AuditTargetType.APPLICATION, saved.getId(), saved.getName())
                    .diff(before, AuditSnapshots.of(saved));
            // Seulement le fait que les identifiants ont change, jamais leur valeur.
            if (!java.util.Objects.equals(authBefore, saved.getAuthConfig())) {
                audit.change("Identifiants d’authentification", "anciens", "modifiés");
            }
            auditLogService.record(audit.description(audit.changes().isEmpty() ? "Application enregistrée sans changement" : "Application modifiée"));
            return applicationMapper.toResponse(saved);
        } catch (RuntimeException e) {
            auditLogService.record(AuditEvent.of(AuditAction.UPDATE, AuditModule.APPLICATION)
                    .target(AuditTargetType.APPLICATION, id, applicationName(id))
                    .description("Modification refusée").failed(e));
            throw e;
        }
    }

    @Override
    @Transactional
    public void delete(UUID id) {
        // Suppression definitive (Super administrateur), refusee si une execution est en cours.
        deletionService.deleteApplicationPermanently(id);
    }

    @Override
    @Transactional(readOnly = true)
    public com.loadpilot.backend.dto.response.MonitoringTestResponse testMonitoring(
            com.loadpilot.backend.dto.request.MonitoringTestRequest request) {
        Application existing = request.applicationId() == null ? null : findOrThrow(request.applicationId());
        // Proxy : saisie du formulaire, sinon celui de l'application, sinon le proxy global ; "Monitoring sans proxy" : en direct.
        com.loadpilot.backend.service.http.NetworkProfile network = request.network() != null
                ? networkSupport.toProfile(request.network(), existing)
                : com.loadpilot.backend.service.http.NetworkProfile.of(existing);
        Boolean withoutProxy = request.monitoring().withoutProxy() != null ? request.monitoring().withoutProxy()
                : existing != null ? existing.getMonitoringWithoutProxy() : null;
        if (Boolean.TRUE.equals(withoutProxy)) network = network.withoutProxy();
        return resourceMonitor.test(monitoringSupport.toConfig(request.monitoring(), existing).withNetwork(network));
    }

    @Override
    @Transactional
    public ApplicationTestResponse testAvailability(UUID id) {
        try {
            Application application = findOrThrow(id);

            // Test selon le mode d'authentification : GET sur l'URL (aucune), POST de connexion (LOGIN_TOKEN), connexion avec
            // des cookies puis verification (SESSION_LOGIN), demande de jeton puis verification facultative (OAuth2), ou
            // verification des identifiants (Bearer, cle API, Basic).
            ApplicationAuthSpec spec = authSupport.toSpec(application);
            Duration timeout = Duration.ofSeconds(timeoutSeconds);
            // Proxy propre a l'application verifie d'abord.
            String proxyUnreachable = com.loadpilot.backend.service.http.NetworkProfile.of(application).proxyUnreachable();
            if (proxyUnreachable != null) {
                return finishTest(application, new CheckOutcome(ApplicationStatus.ERROR, proxyUnreachable, noResponse(proxyUnreachable)));
            }
            CheckOutcome outcome = switch (spec.type()) {
                case LOGIN_TOKEN -> verifyLogin(application);
                case SESSION_LOGIN -> verifySession(application, spec);
                case OAUTH2_CLIENT_CREDENTIALS -> verifyOAuth(application, spec, timeout);
                case BEARER_TOKEN, API_KEY, BASIC -> verifyCredentials(application, spec, timeout, null);
                case NONE -> checkPublicUrl(application, timeout);
            };
            // Mode Session : jeton CSRF deja recupere avec les cookies de la session (verifySession).
            if (outcome.status() == ApplicationStatus.CONNECTED && spec.csrf() != null && spec.type() != ApplicationAuthType.SESSION_LOGIN) {
                outcome = checkCsrf(application, spec, outcome);
            }
            return finishTest(application, outcome);
        } catch (RuntimeException e) {
            auditLogService.record(AuditEvent.of(AuditAction.TEST, AuditModule.APPLICATION)
                    .target(AuditTargetType.APPLICATION, id, applicationName(id))
                    .description("Test de connexion impossible").failed(e));
            throw e;
        }
    }

    /** Resultat d'un test avant enregistrement. */
    private record CheckOutcome(ApplicationStatus status, String message, HttpAvailabilityResult result) {
    }

    private static HttpAvailabilityResult noResponse(String error) {
        return new HttpAvailabilityResult(false, null, 0, error);
    }

    /** Aucune authentification : GET sur l'URL de l'application, 2xx/3xx = CONNECTED. */
    private CheckOutcome checkPublicUrl(Application application, Duration timeout) {
        HttpAvailabilityResult result = availabilityChecker.check(application.getUrl(), timeout,
                com.loadpilot.backend.service.http.NetworkProfile.of(application));
        Integer code = result.httpStatus();
        if (!result.success()) {
            return new CheckOutcome(ApplicationStatus.ERROR, "Application injoignable : " + result.errorMessage() + ".", result);
        }
        if (code != null && code < 400) {
            return new CheckOutcome(ApplicationStatus.CONNECTED, "Application joignable (HTTP " + code + ").", result);
        }
        if (code != null && (code == 401 || code == 403)) {
            return new CheckOutcome(ApplicationStatus.FAILED,
                    "Authentification refusée (" + code + ") : l'application exige une authentification.", result);
        }
        return new CheckOutcome(ApplicationStatus.FAILED, "L'application a répondu avec une erreur (HTTP " + code + ").", result);
    }

    /** Connexion automatique : POST sur l'endpoint de connexion ; 2xx et jeton trouve = CONNECTED. */
    private CheckOutcome verifyLogin(Application application) {
        long startedAt = System.nanoTime();
        try {
            authSupport.resolve(application, timeoutSeconds);
            long elapsed = Duration.ofNanos(System.nanoTime() - startedAt).toMillis();
            return new CheckOutcome(ApplicationStatus.CONNECTED, "Authentification réussie (token obtenu).",
                    new HttpAvailabilityResult(true, 200, elapsed, null));
        } catch (ApplicationAuthenticationException e) {
            Integer code = e.httpStatus();
            HttpAvailabilityResult result = new HttpAvailabilityResult(code != null, code,
                    Duration.ofNanos(System.nanoTime() - startedAt).toMillis(), e.getMessage());
            return switch (e.kind()) {
                case REJECTED -> code != null && (code == 401 || code == 403)
                        ? new CheckOutcome(ApplicationStatus.FAILED, "Identifiants refusés (" + code + ").", result)
                        : new CheckOutcome(ApplicationStatus.FAILED,
                                "L'endpoint de connexion a répondu avec une erreur (HTTP " + code + ") : vérifiez le chemin.", result);
                case TOKEN_NOT_FOUND -> new CheckOutcome(ApplicationStatus.FAILED,
                        "T" + e.getMessage().substring(1) + ".", result);
                case INVALID_RESPONSE -> new CheckOutcome(ApplicationStatus.FAILED,
                        "Réponse de connexion inexploitable : " + e.getMessage() + ".", result);
                case UNREACHABLE -> new CheckOutcome(ApplicationStatus.ERROR,
                        "Endpoint de connexion injoignable : " + e.getMessage() + ".", noResponse(e.getMessage()));
            };
        }
    }

    /**
     * Mode Session : connexion comme un nouvel utilisateur virtuel (sans variables de scenario), puis GET sur l'endpoint
     * de verification avec ses cookies s'il est indique (2xx attendu), puis jeton CSRF avec ces memes cookies.
     */
    private CheckOutcome verifySession(Application application, ApplicationAuthSpec spec) {
        SessionLogin.Verification v = SessionLogin.verify(spec, application.getUrl(),
                com.loadpilot.backend.service.http.NetworkProfile.of(application), objectMapper, timeoutSeconds);
        SessionLogin.Attempt login = v.login();
        HttpAvailabilityResult loginResult = new HttpAvailabilityResult(login.httpStatus() != null, login.httpStatus(), v.loginMs(),
                login.error());
        if (!login.ok()) {
            return switch (login.failure()) {
                case UNREACHABLE -> new CheckOutcome(ApplicationStatus.ERROR,
                        "Endpoint de connexion injoignable : " + login.error() + ".", noResponse(login.error()));
                case REJECTED -> login.httpStatus() == 401 || login.httpStatus() == 403
                        ? new CheckOutcome(ApplicationStatus.FAILED, "Identifiants refusés (" + login.httpStatus() + ").", loginResult)
                        : new CheckOutcome(ApplicationStatus.FAILED, "L'endpoint de connexion a répondu avec une erreur (HTTP "
                                + login.httpStatus() + ") : vérifiez le chemin.", loginResult);
                case REDIRECTED_TO_LOGIN, COOKIE_MISSING -> new CheckOutcome(ApplicationStatus.FAILED,
                        "C" + login.error().substring(1) + ".", loginResult);
                case CSRF -> new CheckOutcome(ApplicationStatus.FAILED, "Connexion impossible : " + login.error() + ".", noResponse(login.error()));
                case CONFIGURATION -> new CheckOutcome(ApplicationStatus.FAILED, "Connexion impossible à tester : " + login.error()
                        + ". Des identifiants qui dépendent du scénario se testent avec « Tester » sur un scénario.", noResponse(login.error()));
            };
        }
        String path = spec.config().verificationPath();
        HttpAvailabilityResult verified = v.verificationStatus() != null
                ? new HttpAvailabilityResult(true, v.verificationStatus(), v.loginMs(), null) : loginResult;
        if (v.verificationError() != null) {
            return new CheckOutcome(ApplicationStatus.ERROR,
                    "Endpoint de vérification injoignable : " + v.verificationError() + ".", noResponse(v.verificationError()));
        }
        if (v.verificationRedirectedToLogin()) {
            return new CheckOutcome(ApplicationStatus.FAILED, "Session refusée : " + path
                    + " redirige vers la page de connexion malgré la connexion.", verified);
        }
        Integer code = v.verificationStatus();
        if (code != null && (code == 401 || code == 403)) {
            return new CheckOutcome(ApplicationStatus.FAILED, "Session refusée par " + path + " (" + code + ").", verified);
        }
        if (code != null && (code < 200 || code >= 300)) {
            return new CheckOutcome(ApplicationStatus.FAILED,
                    "L'endpoint de vérification a répondu avec une erreur (HTTP " + code + ").", verified);
        }
        String message = code != null
                ? "Session ouverte et acceptée par " + path + " (HTTP " + code + ")."
                : "Session ouverte (connexion HTTP " + login.httpStatus() + ").";
        if (v.csrfError() != null) return new CheckOutcome(ApplicationStatus.FAILED, message + " " + v.csrfError() + ".", verified);
        if (spec.csrf() != null) message += " Jeton CSRF obtenu (GET " + spec.csrf().fetchPath() + ").";
        return new CheckOutcome(ApplicationStatus.CONNECTED, message, verified);
    }

    /** Message de refus propre au type d'authentification. */
    private static String refusedMessage(ApplicationAuthType type, int code) {
        return switch (type) {
            case BEARER_TOKEN -> "Jeton refusé (" + code + ").";
            case API_KEY -> "Clé API refusée (" + code + ").";
            case BASIC -> "Identifiants Basic refusés (" + code + ").";
            case OAUTH2_CLIENT_CREDENTIALS -> "Jeton OAuth2 refusé (" + code + ").";
            default -> "Identifiants refusés (" + code + ").";
        };
    }

    /**
     * OAuth2 Client Credentials : demande de jeton au point de jeton ; puis, si un endpoint de verification est indique, les
     * deux GET de verifyCredentials avec ce jeton.
     */
    private CheckOutcome verifyOAuth(Application application, ApplicationAuthSpec spec, Duration timeout) {
        long startedAt = System.nanoTime();
        ResolvedAuth auth;
        try {
            auth = authSupport.resolve(application, timeoutSeconds);
        } catch (ApplicationAuthenticationException e) {
            Integer code = e.httpStatus();
            HttpAvailabilityResult result = new HttpAvailabilityResult(code != null, code,
                    Duration.ofNanos(System.nanoTime() - startedAt).toMillis(), e.getMessage());
            String message = Character.toUpperCase(e.getMessage().charAt(0)) + e.getMessage().substring(1) + ".";
            return switch (e.kind()) {
                case REJECTED -> new CheckOutcome(ApplicationStatus.FAILED, message, result);
                case TOKEN_NOT_FOUND, INVALID_RESPONSE -> new CheckOutcome(ApplicationStatus.FAILED,
                        "Réponse du point de jeton inexploitable : " + e.getMessage() + ".", result);
                case UNREACHABLE -> new CheckOutcome(ApplicationStatus.ERROR,
                        "Point de jeton injoignable : " + e.getMessage() + ".", noResponse(e.getMessage()));
            };
        }
        String obtained = "Jeton obtenu" + (auth.lifetime() != null
                ? " (valable " + auth.lifetime().toSeconds() + " s, renouvelé avant expiration)"
                : " (durée de vie non indiquée : renouvelé seulement après un 401)");
        String path = spec.config().verificationPath();
        if (path == null || path.isBlank()) {
            return new CheckOutcome(ApplicationStatus.CONNECTED, obtained + ".",
                    new HttpAvailabilityResult(true, 200, Duration.ofNanos(System.nanoTime() - startedAt).toMillis(), null));
        }
        CheckOutcome verified = verifyCredentials(application, spec, timeout, auth);
        if (verified.status() == ApplicationStatus.CONNECTED) {
            return new CheckOutcome(ApplicationStatus.CONNECTED, obtained + " et accepté par " + path + " (HTTP "
                    + verified.result().httpStatus() + ").", verified.result());
        }
        return new CheckOutcome(verified.status(), obtained + ". " + verified.message(), verified.result());
    }

    /**
     * Bearer, cle API, Basic et OAuth2 : deux GET sur l'endpoint de verification, sans identifiants (401/403 attendu) puis
     * avec (2xx attendu) ; "resolved" : authentification deja obtenue (OAuth2), sinon resolue ici.
     */
    private CheckOutcome verifyCredentials(Application application, ApplicationAuthSpec spec, Duration timeout, ResolvedAuth resolved) {
        String path = spec.config().verificationPath();
        if (path == null || path.isBlank()) {
            return new CheckOutcome(ApplicationStatus.FAILED,
                    "Endpoint de vérification manquant : modifiez l'application pour indiquer un endpoint protégé (ex : /api/auth/verify).",
                    noResponse(null));
        }
        String verifyUrl = UrlResolver.resolve(application.getUrl(), path);

        com.loadpilot.backend.service.http.NetworkProfile network = com.loadpilot.backend.service.http.NetworkProfile.of(application);
        HttpAvailabilityResult anonymous = availabilityChecker.check(verifyUrl, timeout, network);
        if (!anonymous.success()) {
            return new CheckOutcome(ApplicationStatus.ERROR,
                    "Endpoint de vérification injoignable : " + anonymous.errorMessage() + ".", anonymous);
        }
        Integer anonymousCode = anonymous.httpStatus();
        if (anonymousCode != null && anonymousCode >= 200 && anonymousCode < 300) {
            return new CheckOutcome(ApplicationStatus.FAILED,
                    "Endpoint non protégé : choisissez un endpoint qui exige l'authentification.", anonymous);
        }
        if (anonymousCode == null || (anonymousCode != 401 && anonymousCode != 403)) {
            return new CheckOutcome(ApplicationStatus.FAILED,
                    "L'endpoint de vérification a répondu HTTP " + anonymousCode
                            + " sans identifiants (attendu 401 ou 403) : vérifiez le chemin.", anonymous);
        }

        ResolvedAuth auth = resolved != null ? resolved : authSupport.resolve(application, timeoutSeconds);
        HttpAvailabilityResult authenticated = availabilityChecker.check(auth.applyToUrl(verifyUrl), auth.headers(), timeout, network);
        Integer code = authenticated.httpStatus();
        if (!authenticated.success()) {
            return new CheckOutcome(ApplicationStatus.ERROR,
                    "Endpoint de vérification injoignable : " + authenticated.errorMessage() + ".", authenticated);
        }
        if (code != null && code >= 200 && code < 300) {
            return new CheckOutcome(ApplicationStatus.CONNECTED, "Identifiants valides (HTTP " + code + ").", authenticated);
        }
        if (code != null && (code == 401 || code == 403)) {
            return new CheckOutcome(ApplicationStatus.FAILED, refusedMessage(spec.type(), code), authenticated);
        }
        return new CheckOutcome(ApplicationStatus.FAILED,
                "L'endpoint de vérification a répondu avec une erreur (HTTP " + code + ").", authenticated);
    }

    /**
     * Protection CSRF : jeton recupere comme par un utilisateur virtuel, avec l'authentification de l'application
     * (Connexion auto : nouvelle connexion) ; sans jeton, le test echoue.
     */
    private CheckOutcome checkCsrf(Application application, ApplicationAuthSpec spec, CheckOutcome outcome) {
        String error;
        try {
            ResolvedAuth auth = authSupport.resolve(application, timeoutSeconds);
            error = com.loadpilot.backend.service.execution.CsrfProtection.check(spec, auth, application.getUrl(),
                    com.loadpilot.backend.service.http.NetworkProfile.of(application), objectMapper, timeoutSeconds);
        } catch (ApplicationAuthenticationException e) {
            error = "Jeton CSRF : connexion à l'application impossible avant de le récupérer, " + e.getMessage();
        }
        if (error != null) return new CheckOutcome(ApplicationStatus.FAILED, outcome.message() + " " + error + ".", outcome.result());
        return new CheckOutcome(outcome.status(), outcome.message() + " Jeton CSRF obtenu (GET " + spec.csrf().fetchPath() + ").",
                outcome.result());
    }

    /** Enregistre le resultat du test (statut, message, date), l'audit et construit la reponse. */
    private ApplicationTestResponse finishTest(Application application, CheckOutcome outcome) {
        String message = outcome.message();
        application.setStatus(outcome.status());
        application.setStatusMessage(message.length() > 1000 ? message.substring(0, 1000) : message);
        application.setStatusCheckedAt(Instant.now());
        applicationRepository.save(application);
        auditLogService.record(AuditEvent.of(AuditAction.TEST, AuditModule.APPLICATION)
                .target(AuditTargetType.APPLICATION, application.getId(), application.getName())
                .description("Test de connexion : " + switch (outcome.status()) {
                    case CONNECTED -> "application joignable";
                    case FAILED -> message.contains("Jeton CSRF") ? "jeton CSRF non obtenu" : "authentification refusée";
                    case ERROR -> message.startsWith("Proxy injoignable") ? "proxy injoignable" : "application injoignable";
                }));
        return new ApplicationTestResponse(outcome.status(), outcome.result().httpStatus(),
                outcome.result().responseTimeMs(), message);
    }

    private Application findOrThrow(UUID id) {
        return applicationRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Application introuvable : " + id));
    }

    /** Nom de l'application pour le journal ; ne leve jamais d'exception. */
    private String applicationName(UUID id) {
        try {
            return applicationRepository.findById(id).map(Application::getName).orElse("Application introuvable");
        } catch (RuntimeException e) {
            return "Application introuvable";
        }
    }
}

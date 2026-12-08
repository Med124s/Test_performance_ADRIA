package com.loadpilot.backend.service.audit;

import com.loadpilot.backend.entity.Application;
import com.loadpilot.backend.entity.Scenario;
import com.loadpilot.backend.entity.ScheduledExecution;
import com.loadpilot.backend.entity.Step;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/** Valeurs d'un objet avant et apres une modification, pour l'avant -> apres du journal d'audit (sans secret). */
public final class AuditSnapshots {

    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(ZoneId.systemDefault());

    private AuditSnapshots() {
    }

    public static Map<String, Object> of(Application a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("Nom", a.getName());
        m.put("URL", a.getUrl());
        m.put("Description", shorten(a.getDescription()));
        m.put("Authentification", a.getAuthType() == null ? null : switch (a.getAuthType()) {
            case NONE -> "Aucune";
            case BEARER_TOKEN -> "Jeton Bearer";
            case API_KEY -> "Clé d’API";
            case BASIC -> "Identifiant et mot de passe (Basic)";
            case LOGIN_TOKEN -> "Connexion auto";
            case SESSION_LOGIN -> "Session (cookies)";
            case OAUTH2_CLIENT_CREDENTIALS -> "OAuth2 (Client Credentials)";
            default -> a.getAuthType().name();
        });
        m.put("Supervision CPU / RAM", a.getMonitoringType() == null ? null : switch (a.getMonitoringType()) {
            case NONE -> "Aucune";
            default -> a.getMonitoringType().name().charAt(0) + a.getMonitoringType().name().substring(1).toLowerCase();
        });
        // Proxy : jamais le mot de passe.
        com.loadpilot.backend.enums.ProxyMode proxy = a.getProxyMode() == null ? com.loadpilot.backend.enums.ProxyMode.INHERIT : a.getProxyMode();
        m.put("Proxy", switch (proxy) {
            case INHERIT -> "Proxy du serveur";
            case NONE -> "Aucun proxy";
            case CUSTOM -> "Proxy de l’application";
        });
        m.put("Hôte du proxy", a.getProxyHost());
        m.put("Port du proxy", a.getProxyPort());
        m.put("Identifiant du proxy", a.getProxyUsername());
        m.put("Supervision sans proxy", Boolean.TRUE.equals(a.getMonitoringWithoutProxy()) ? "Oui" : null);
        java.util.List<com.loadpilot.backend.service.http.TlsTrust.CertificateInfo> cas =
                com.loadpilot.backend.service.http.TlsTrust.describe(a.getTlsCaCertificate());
        m.put("Autorités de certification TLS", cas.isEmpty() ? null
                : String.join(" ; ", cas.stream().map(com.loadpilot.backend.service.http.TlsTrust.CertificateInfo::subject).toList()));
        // Protection CSRF : chemins et noms seulement, jamais de jeton.
        boolean csrf = a.getCsrfFetchPath() != null;
        m.put("Protection CSRF", csrf ? "Activée" : "Désactivée");
        m.put("Jeton CSRF : récupération", csrf ? "GET " + a.getCsrfFetchPath() : null);
        m.put("Jeton CSRF : lu dans", csrf && a.getCsrfTokenSource() != null ? switch (a.getCsrfTokenSource()) {
            case HEADER -> "en-tête " + a.getCsrfTokenLocation();
            case COOKIE -> "cookie " + a.getCsrfTokenLocation();
            case JSON -> "JSON " + a.getCsrfTokenLocation();
            case HTML -> "HTML " + a.getCsrfTokenLocation();
        } : null);
        m.put("Jeton CSRF : envoyé dans", csrf ? "en-tête " + a.getCsrfHeaderName() : null);
        m.put("Jeton CSRF : requêtes", csrf && a.getCsrfMethods() != null ? switch (a.getCsrfMethods()) {
            case WRITES -> "Écritures (POST, PUT, PATCH, DELETE)";
            case ALL -> "Toutes";
        } : null);
        m.put("Jeton CSRF : portée", csrf && a.getCsrfScope() != null ? switch (a.getCsrfScope()) {
            case VIRTUAL_USER -> "Par utilisateur virtuel";
            case SHARED -> "Partagée (jeton de la Connexion auto ou d’OAuth2)";
        } : null);
        m.put("Jeton CSRF : connexion", csrf && Boolean.TRUE.equals(a.getCsrfLogin()) ? "Envoyé aussi à la connexion" : null);
        return m;
    }

    public static Map<String, Object> of(Scenario s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("Nom", s.getName());
        m.put("Description", shorten(s.getDescription()));
        m.put("Mode de charge", s.getLoadMode() == com.loadpilot.backend.enums.LoadMode.STRESS ? "Stress (montée automatique)" : "Manuel");
        m.put("Vitesse de montée du stress (req/s par seconde)", s.getLoadMode() == com.loadpilot.backend.enums.LoadMode.STRESS
                ? com.loadpilot.backend.service.execution.StressSettings.rampOrDefault(s.getStressRampStep()) : null);
        m.put("Utilisateurs virtuels", s.getVirtualUsers());
        m.put("Montée en charge (s)", s.getRampUpSeconds());
        m.put("Durée (s)", s.getDurationSeconds());
        m.put("Itérations", s.getIterations());
        m.put("Temps de réflexion (ms)", s.getThinkTimeMs());
        m.put("Variation du temps de réflexion (± %)", s.getThinkTimeVariationPercent());
        m.put("Débit cible (req/s)", s.getTargetRps());
        m.put("Taux d’erreurs maximal (%)", s.getMaxErrorRatePercent());
        m.put("P95 maximal (ms)", s.getMaxP95Ms());
        m.put("Frein automatique : taux d’erreurs (%)", s.getErrorBrakeRatePercent());
        m.put("Frein automatique : fenêtre (s)", s.getErrorBrakeRatePercent() == null ? null : s.getErrorBrakeWindowSeconds());
        boolean throttleOn = !Boolean.FALSE.equals(s.getThrottleOn429());
        m.put("Ralentissement sur 429", throttleOn ? "Actif" : "Désactivé");
        m.put("Attente après un 429 sans Retry-After (s)", throttleOn ? s.getThrottleDefaultDelaySeconds() : null);
        m.put("Rejeux après un 429", throttleOn ? s.getThrottleMaxRetries() : null);
        m.put("Statut", s.getStatus() == null ? null : switch (s.getStatus().name()) {
            case "ACTIVE" -> "Actif";
            case "INACTIVE" -> "Inactif";
            case "DRAFT" -> "Brouillon";
            default -> s.getStatus().name();
        });
        return m;
    }

    public static Map<String, Object> of(Step s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("Nom de l’étape", s.getName());
        m.put("Méthode", s.getMethod() != null ? s.getMethod().name() : null);
        m.put("URL de l’étape", s.getUrl());
        m.put("Statut HTTP attendu", s.getExpectedStatus());
        m.put("Délai maximal (s)", s.getTimeoutSeconds());
        m.put("Temps de réflexion de l’étape (ms)", s.getThinkTimeMs());
        m.put("Temps de réponse maximal (ms)", s.getMaxResponseTimeMs());
        m.put("Assertion JSON", s.getAssertionJsonPath() == null || s.getAssertionJsonPath().isBlank() ? null
                : s.getAssertionJsonPath() + (s.getAssertionJsonOperator() == com.loadpilot.backend.enums.JsonAssertionOperator.CONTAINS
                        ? " contient…" : " égale…"));
        return m;
    }

    public static Map<String, Object> of(ScheduledExecution s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("Nom", s.getName());
        m.put("Scénario", s.getScenario() != null ? s.getScenario().getName() : null);
        m.put("Fréquence", s.getScheduleType() == null ? null : switch (s.getScheduleType().name()) {
            case "ONE_TIME" -> "Une seule fois";
            case "RECURRING" -> "Récurrente";
            default -> s.getScheduleType().name();
        });
        m.put("Expression CRON", s.getCronExpression());
        m.put("Date prévue", date(s.getRunAt()));
        m.put("Fuseau horaire", s.getTimezone());
        m.put("Fin", date(s.getEndAt()));
        return m;
    }

    private static String date(Instant instant) {
        return instant == null ? null : DATE_TIME.format(instant);
    }

    private static String shorten(String text) {
        if (text == null) {
            return null;
        }
        String t = text.strip();
        return t.length() > 120 ? t.substring(0, 119) + "…" : t;
    }
}

package com.loadpilot.backend.mapper;

import com.loadpilot.backend.entity.AppUser;
import com.loadpilot.backend.entity.Execution;
import com.loadpilot.backend.service.report.ThroughputCalculator;
import java.math.BigDecimal;
import java.util.UUID;
import org.mapstruct.Named;

/** Conversions partagees par les mappers MapStruct. */
public final class MapperSupport {

    private MapperSupport() {
    }

    @Named("uuidToString")
    public static String uuidToString(UUID id) {
        return id != null ? id.toString() : null;
    }

    /** Nom d'affichage du createur : username si connu, sinon son identifiant Keycloak. */
    @Named("appUserDisplayName")
    public static String appUserDisplayName(AppUser appUser) {
        if (appUser == null) {
            return null;
        }
        return appUser.getUsername() != null ? appUser.getUsername() : appUser.getKeycloakSubject();
    }

    /** Raison principale du statut (voir ExecutionStatusReason). */
    @Named("executionStatusReason")
    public static String executionStatusReason(Execution execution) {
        return com.loadpilot.backend.service.execution.ExecutionStatusReason.of(execution);
    }

    /** Resultat du test de stress ; null en mode manuel. */
    @Named("executionStress")
    public static com.loadpilot.backend.dto.response.StressResultResponse executionStress(Execution e) {
        if (e.getLoadMode() != com.loadpilot.backend.enums.LoadMode.STRESS) return null;
        java.util.List<String> criteria = e.getBreakpointCriteria() == null || e.getBreakpointCriteria().isBlank()
                ? java.util.List.of() : java.util.List.of(e.getBreakpointCriteria().split(","));
        return new com.loadpilot.backend.dto.response.StressResultResponse(e.getStressOutcome(), e.getStressLimit(),
                e.getStressMessage(), e.getStressPeakVirtualUsers(), e.getStressPeakOfferedRps(), criteria,
                e.getBreakpointOnsetSeconds(), e.getBreakpointDetectedSeconds(), e.getBreakpointVirtualUsers(),
                e.getBreakpointOfferedRps(), e.getBreakpointThroughputRps(), e.getBreakpointP95Ms(), e.getBaselineP95Ms(),
                e.getBreakpointRefusalPercent(), e.getStressRampStep(), e.getBreakpointWindowOfferedRps());
    }

    /** Compteurs de la protection CSRF ; null si l'application n'en avait pas (ou execution anterieure). */
    public static com.loadpilot.backend.dto.response.CsrfCountersResponse executionCsrf(Execution e) {
        if (e.getCsrfFetches() == null) return null;
        return new com.loadpilot.backend.dto.response.CsrfCountersResponse(e.getCsrfFetches(),
                e.getCsrfFailures() != null ? e.getCsrfFailures() : 0, e.getCsrfRenewals() != null ? e.getCsrfRenewals() : 0);
    }

    /** Compteurs de connexion du mode Session ; null dans les autres modes (ou execution anterieure). */
    public static com.loadpilot.backend.dto.response.SessionCountersResponse executionSession(Execution e) {
        if (e.getSessionLogins() == null) return null;
        return new com.loadpilot.backend.dto.response.SessionCountersResponse(e.getSessionLogins(),
                e.getSessionLoginFailures() != null ? e.getSessionLoginFailures() : 0,
                e.getSessionRenewals() != null ? e.getSessionRenewals() : 0);
    }

    /** Demandes de jeton de la Connexion auto ou d'OAuth2 ; null pour les autres authentifications (ou execution anterieure). */
    public static com.loadpilot.backend.dto.response.AuthTokenCountersResponse executionAuthToken(Execution e) {
        if (e.getAuthTokenRequests() == null) return null;
        return new com.loadpilot.backend.dto.response.AuthTokenCountersResponse(e.getAuthTokenRequests(),
                e.getAuthTokenFailures() != null ? e.getAuthTokenFailures() : 0,
                e.getAuthTokenEarlyRenewals() != null ? e.getAuthTokenEarlyRenewals() : 0,
                e.getAuthTokenRenewals() != null ? e.getAuthTokenRenewals() : 0);
    }

    /** Serie d'essais de stress de l'execution ; null hors serie. */
    @Named("executionSeries")
    public static com.loadpilot.backend.dto.response.StressSeriesRefResponse executionSeries(Execution e) {
        if (e.getSeriesId() == null) return null;
        return new com.loadpilot.backend.dto.response.StressSeriesRefResponse(e.getSeriesId().toString(),
                e.getSeriesIndex() != null ? e.getSeriesIndex() : 1);
    }

    @Named("executionThroughput")
    public static BigDecimal executionThroughput(Execution execution) {
        int executed = execution.getSuccessfulSteps() + execution.getFailedSteps();
        return ThroughputCalculator.compute(executed, execution.activeDurationMs());
    }
}

package com.loadpilot.backend.dto.response;

import java.util.List;
import java.util.UUID;

/**
 * Observation experimentale de la capacite maximale soutenable du mode stress V2 (CAP-OBS), calculee a la lecture sur
 * l'historique des fenetres (P2) a partir des fenetres deja jugees (P3-ERR, P4-QI, SAT-OBS, latence severe et refus
 * recalcules).
 * decisional vaut toujours false. state : COMPLETE, TRUNCATED_BY_V1_STOP (aucun point confirme et test arrete pendant une
 * serie en cours), INCOMPLETE_HISTORY, BASELINE_UNUSABLE ou NOT_AVAILABLE.
 */
public record SustainableCapacityResponse(
        UUID executionId,
        boolean decisional,
        String label,
        String state,
        String stateReason,
        /** Statut de l'historique P2, null sans historique. */
        String historyStatus,
        Settings settings,
        /** null quand l'observation n'est pas calculable (NOT_AVAILABLE, BASELINE_UNUSABLE, reference incomplete). */
        Result result,
        List<Criterion> criteria,
        List<Integer> stableWindows,
        /** Fenetres ecartees car limitees par LoadPilot (P4-QI). */
        List<Integer> excludedByInjection,
        /** Plus haut P95 des fenetres 2 a 7 (ms), reference de la latence severe. */
        Long referenceP95Ms,
        boolean measuresVersion1,
        List<Window> windows,
        List<String> notes
) {

    public record Settings(String version, boolean provisional, long latencyFactor, long latencyMarginMs, int minLatencySamples,
            int refusalDivisor, int minOperations, String errorCriterionVersion, String injectionFidelityVersion, String saturationVersion) {
    }

    /**
     * kind : SUSTAINABLE_CAPACITY (point confirme), LOWER_BOUND (aucun point : au moins cette valeur), NOT_CONCLUDED (aucun
     * point, serie en cours a la fin : dernier niveau stable seulement) ou UNDETERMINED.
     * capacityOpsPerSecond : operations lancees par seconde de la fenetre "window", avec son debit offert moyen et ses
     * tentatives (auxiliaires comprises). Encadrement [lowerBound ; upperBound] dans boundUnit (OPERATIONS, ou ATTEMPTS
     * si la fenetre du debut est limitee par LoadPilot), null sans point confirme.
     */
    public record Result(String kind, Integer window, Long windowStartSecond, Double capacityOpsPerSecond, Double offeredRpsMean,
            Double attemptsPerSecond, Integer onsetWindow, Long onsetStartSecond, Double onsetOfferedRpsMean, List<String> onsetCriteria,
            boolean onsetLimitedByLoadPilot, Double lowerBound, Double upperBound, String boundUnit) {
    }

    /**
     * Serie d'un critere : ERRORS_DEGRADATION, ERRORS_FAILURE, SEVERE_LATENCY, REFUSALS ou SATURATION (debut = genou ;
     * onsetFromFirstTrueWindow si le genou n'est pas calculable et que le debut est la premiere fenetre vraie).
     */
    public record Criterion(String criterion, boolean confirmed, Integer onsetWindow, Integer confirmedWindow, int unfinishedTrueWindows,
            boolean onsetFromFirstTrueWindow) {
    }

    /** Une fenetre jugeable (index >= 8) : statuts V, F, DM ou ABSENT par critere (saturation : aussi NA), statut P4-QI, stable. */
    public record Window(int index, Long startSecond, boolean present, Double offeredRpsMean, Long launchedOperations,
            Double launchedPerSecond, Double attemptsPerSecond, Long operations, Long refusals, Long latencyP95Ms, Long latencySamples,
            String errorsDegradation, String errorsFailure, String severeLatency, String refusalsStatus, String saturation, String injection,
            boolean stable) {
    }
}

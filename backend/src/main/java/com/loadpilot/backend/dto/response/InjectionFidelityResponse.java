package com.loadpilot.backend.dto.response;

import java.util.List;
import java.util.UUID;

/**
 * Observation experimentale de la fidelite d'injection du mode stress V2 (P4-QI), calculee a la lecture sur l'historique
 * des fenetres (P2) : Qi = operations lancees / (debit offert moyen x duree). decisional vaut toujours false. state :
 * COMPLETE, INCOMPLETE_HISTORY (calculee quand meme) ou NOT_AVAILABLE (pas d'historique).
 */
public record InjectionFidelityResponse(
        UUID executionId,
        boolean decisional,
        String label,
        String state,
        String stateReason,
        /** Statut de l'historique P2, null sans historique. */
        String historyStatus,
        Settings settings,
        Summary summary,
        /** Plus haut P95 des fenetres 2 a 7 (ms) et seuil du retard de reveil qui en decoule (us). */
        Long referenceP95Ms,
        long wakeLagThresholdUs,
        boolean measuresVersion1,
        List<Window> windows,
        List<String> notes
) {

    public record Settings(String version, boolean provisional, double limitedRatio, double catchUpRatio, int toleranceOperations,
            int minExpectedOperations, int transitionWindow, long wakeLagFloorMs, int wakeLagReferencePercent, double injectorCpuPercent,
            double gcPercent) {
    }

    /** Synthese sur les fenetres jugees ; overallQi = somme des lancees / somme des attendues. */
    public record Summary(int judgedWindows, Double overallQi, Double minQi, Integer minQiWindow, int limitedWindows,
            Integer firstLimitedWindow, int catchUpWindows) {
    }

    /**
     * Une fenetre de l'historique. status : NORMAL, LIMITED_BY_LOADPILOT, CATCH_UP ou NOT_JUDGED (notJudgedReason).
     * transition : premiere fenetre de la montee. Les indices de cause ne sont pas des verdicts.
     */
    public record Window(int index, long startSecond, boolean partial, Double offeredRpsMean, int loadLevelsNoted,
            Double expectedOperations, long launchedOperations, Double qi, String status, String notJudgedReason, boolean transition,
            Boolean poolBehind, long lateTakes, Long wakeLagP95Us, Boolean wakeLagHigh, Double injectorCpuMaxPct, Boolean injectorCpuHigh,
            Double gcPctMax, Boolean gcHigh, long auxiliaryLaunched, long notSent, Integer activeVirtualUsersLast) {
    }
}

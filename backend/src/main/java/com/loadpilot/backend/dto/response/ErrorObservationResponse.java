package com.loadpilot.backend.dto.response;

import java.util.List;
import java.util.UUID;

/**
 * Observation experimentale du critere d'erreurs techniques du mode stress V2 (P3-ERR), calculee a la lecture sur
 * l'historique des fenetres (P2). decisional vaut toujours false : ce n'est pas un verdict, le statut de l'execution
 * reste celui de la V1. state : COMPLETE, TRUNCATED_BY_V1_STOP (test arrete pendant une serie en cours),
 * INCOMPLETE_HISTORY, BASELINE_UNUSABLE ou NOT_AVAILABLE (pas d'historique, ou test termine avant 40 s).
 */
public record ErrorObservationResponse(
        UUID executionId,
        boolean decisional,
        String label,
        String state,
        String stateReason,
        /** Statut de l'historique P2 (COMPLETE, INCOMPLETE, INTERRUPTED, RECORDING), null sans historique. */
        String historyStatus,
        Settings settings,
        Reference reference,
        List<Window> windows,
        Point degradation,
        Point failure,
        int judgedWindows,
        /** false si plus de T fenetres ont ete jugees : la borne de la garantie ne s'applique plus. */
        boolean guaranteeApplicable,
        /** true si au moins une fenetre a des mesures de version 1. */
        boolean measuresVersion1,
        List<String> notes
) {

    /** Reglages appliques, provisoires, avec leur version. */
    public record Settings(String version, boolean provisional, String scale, String variance, double kappa, double tau,
            double alpha, int maxJudgedWindows, double zStar, String a2Test, String a2Threshold, int minOperations,
            int minRisePoints, int failureDivisor) {
    }

    /** Reference de depart (fenetres 2 a 7), jamais enrichie dans cette sous-phase. */
    public record Reference(int firstWindow, int lastWindow, long technicalErrors, long operations, long responses, long successes,
            double smoothedRate, boolean enriched) {
    }

    /**
     * Une fenetre jugeable (index >= 8). degradation / failure : V, F, DM (donnees manquantes, notJudgedReason) ou ABSENT
     * (absente de l'historique). a1, a2, a3, binomialTail, delta et zScore : null si la fenetre n'est pas jugee.
     */
    public record Window(int index, Long startSecond, Double offeredRpsMean, Long operations, Long technicalErrors,
            String degradation, String failure, String notJudgedReason, Boolean a1, Boolean a2, Boolean a3,
            Double binomialTail, Double delta, Double zScore) {
    }

    /**
     * Premier point observe pour un critere : confirmed, fenetre du debut de l'anomalie et de la confirmation, debut en
     * secondes et debit offert moyen (consigne) de la fenetre du debut ; sinon fenetres vraies d'une serie inachevee.
     */
    public record Point(boolean confirmed, Integer onsetWindow, Integer confirmedWindow, Long onsetSecond, Double onsetOfferedRpsMean,
            int unfinishedTrueWindows) {
    }
}

package com.loadpilot.backend.dto.response;

import java.util.List;
import java.util.UUID;

/**
 * Observation experimentale du critere de saturation du mode stress V2 (SAT-OBS), calculee a la lecture sur l'historique
 * des fenetres (P2) : le debit traite cesse de suivre la charge presentee alignee. decisional vaut toujours false. state :
 * COMPLETE, TRUNCATED_BY_V1_STOP (serie en cours a l'arret du test), INCOMPLETE_HISTORY (calculee quand meme) ou
 * NOT_AVAILABLE (pas d'historique, ou test termine avant la fenetre 13).
 */
public record SaturationObservationResponse(
        UUID executionId,
        boolean decisional,
        String label,
        String state,
        String stateReason,
        /** Statut de l'historique P2, null sans historique. */
        String historyStatus,
        Settings settings,
        /** null quand l'observation n'est pas calculable. */
        Result result,
        int judgedWindows,
        boolean measuresVersion1,
        List<Window> windows,
        List<String> notes
) {

    public record Settings(String version, boolean provisional, int firstJudgedWindow, int blockWindows, double maxSlope,
            double maxEfficiency, int minResults, double minLoadVariationRps, double queueStdErrors, double auxiliaryShareFloor,
            double auxiliaryVariationRatio, String injectionFidelityVersion) {
    }

    /**
     * kind : CONFIRMED, IN_CONFIRMATION (serie en cours, jamais un point) ou NOT_OBSERVED. firstTrueWindow : premiere
     * fenetre vraie de la serie ; confirmedWindow : fenetre qui la complete. Genou (debut de l'anomalie) et plateau : null
     * sans serie, ou si trop peu de fenetres utilisables ; approches (observes, non confirmes) pour IN_CONFIRMATION.
     */
    public record Result(String kind, Integer firstTrueWindow, Integer confirmedWindow, int unfinishedTrueWindows, Integer hingeWindow,
            Integer kneeWindow, Long kneeStartSecond, Double kneeAlignedPresentedRps, Double kneeLaunchedRps, Double slopeBeforeKnee,
            Double slopeAfterKnee, Double plateauTreatedRps, Integer plateauToWindow, Integer kneeFitPoints) {
    }

    /**
     * Une fenetre jugeable (index >= 8). status : V, F, NA, DM ou ABSENT, avec la raison d'une fenetre non jugee. Pente,
     * erreur standard et variation de la charge sur le bloc [k - 5, k] ; indices sans verdict : pente de "en vol / charge
     * presentee" (file qui se remplit) et part des requetes auxiliaires (a confirmer si elle varie).
     */
    public record Window(int index, Long startSecond, boolean present, boolean partial, Long operations, Long technicalErrors,
            Double launchedRps, Double alignedPresentedRps, Double treatedRps, Double efficiency, Long avgResponseMs, Double slope,
            Double slopeStdError, Double loadVariationRps, String status, String notJudgedReason, String injection, Long inFlightLast,
            Double occupancySlope, Boolean queueGrowing, Double auxiliaryShare, Boolean auxiliaryToConfirm) {
    }
}

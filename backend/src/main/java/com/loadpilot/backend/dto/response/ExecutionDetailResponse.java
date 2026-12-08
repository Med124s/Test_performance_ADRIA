package com.loadpilot.backend.dto.response;

import com.loadpilot.backend.enums.ExecutionStatus;
import java.time.Instant;
import java.util.List;

public record ExecutionDetailResponse(
        String id,
        String scenarioId,
        String scenarioName,
        Instant startedAt,
        Instant finishedAt,
        ExecutionStatus status,
        Integer virtualUsers,
        Integer rampUpSeconds,
        Integer durationSeconds,
        Integer iterations,
        Integer totalSteps,
        Integer successfulSteps,
        Integer failedSteps,
        Long duration,
        String errorMessage,
        List<ExecutionStepResultResponse> results,
        /** Detail des requetes conserve (null = execution anterieure : aucun detail). */
        com.loadpilot.backend.enums.RequestDetailMode requestDetailMode,
        /** Plafond memoire atteint : l'echantillon des requetes reussies a ete arrete en cours de route. */
        boolean detailSampleCapReached,
        long detailedFailures,
        long detailedSamples,
        /** Conservation : detail des requetes ou en-tetes / corps supprimes, option « Conserver ». */
        ResultsRetentionResponse retention,
        /** Debit (req/s, temps de pause exclu) et taux d'erreurs (%) : memes formules que les Metric
         * (PerformanceAggregates), sans les recharger ; null si rien a mesurer. */
        Double throughputRps,
        Double errorRatePercent,
        /** Mode de charge, et resultat du test de stress (null en mode manuel). */
        com.loadpilot.backend.enums.LoadMode loadMode,
        StressResultResponse stress,
        /** Serie d'essais de stress de l'execution ; null hors serie. */
        StressSeriesRefResponse series,
        /** Protection CSRF : requetes ajoutees par LoadPilot ; null sans protection. */
        CsrfCountersResponse csrf,
        /** Mode Session : connexions des utilisateurs virtuels ; null dans les autres modes. */
        SessionCountersResponse session,
        /** Connexion auto, OAuth2 : demandes de jeton ; null pour les autres authentifications. */
        AuthTokenCountersResponse authToken
) {
}

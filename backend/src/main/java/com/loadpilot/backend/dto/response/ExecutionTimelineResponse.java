package com.loadpilot.backend.dto.response;

import java.util.List;

/** Analyse dans le temps d'une execution : series alignees sur les instants "t" (secondes depuis le debut). */
public record ExecutionTimelineResponse(
        String source,
        boolean virtualUsersAvailable,
        int bucketSeconds,
        long durationMs,
        List<Integer> t,
        List<Integer> activeVirtualUsers,
        List<Integer> requests,
        List<Double> throughput,
        List<Long> avgMs,
        List<Long> p95Ms,
        /** P99 par intervalle, null sous 100 requetes (un P99 sur moins de valeurs n'est que le maximum) ; null pour un rapport fige avant son ajout. */
        List<Long> p99Ms,
        List<Integer> errors,
        /** Part de l'intervalle passee en pause (0..1). */
        List<Double> pausedRatio,
        List<StepSeries> steps,
        List<String> errorTypes,
        List<ErrorPoint> errorPoints,
        List<PauseRange> pauses,
        List<Insight> insights,
        /** Tableau « Évolution des étapes pendant le test » (null si aucune requete). */
        StepEvolution stepEvolution,
        /** CPU / RAM du processus de l'application testee sur le meme axe "t" ; null sans monitoring. */
        ResourceSeries resources,
        /** Debut du test (epoch ms) : t = 0. */
        long startEpochMs,
        /** Intervalle de la requete la plus rapide / la plus lente (memes requetes que les cartes Minimum / Maximum). */
        ExtremeMarker fastest,
        ExtremeMarker slowest,
        /** Message quand aucune analyse n'est possible (aucune requete enregistree). */
        String message
) {
    /**
     * Comparaison debut / fin du test par etape (voir StepEvolutionAnalyzer). Secondes en temps
     * actif (pauses retirees) ; comparable = false : message explique pourquoi (test trop court...).
     */
    public record StepEvolution(boolean comparable, String message, double stableSeconds, double startFromSeconds,
            double startToSeconds, double endFromSeconds, double endToSeconds, List<StepTrend> steps) {
    }

    /**
     * Mesures du processus teste alignees sur "t" : moyenne des mesures tombant dans chaque intervalle,
     * null sans mesure (une mesure toutes les intervalSeconds : la courbe relie les points).
     * cpuPercent en % d'un coeur ; memoryMb en Mo (memoryMetric : metrique lue).
     */
    public record ResourceSeries(String source, int intervalSeconds, String memoryMetric, String message, int sampleCount,
            List<Double> cpuPercent, List<Double> memoryMb) {
    }

    /** Repere d'une requete extreme : indice de l'intervalle, temps de reponse, seconde depuis le debut. */
    public record ExtremeMarker(int bucket, long responseTimeMs, double atSeconds) {
    }

    /** trend : DEGRADED, WATCH, STABLE, INSUFFICIENT (pas assez de requetes pour comparer). */
    public record StepTrend(String key, String name, String method, String trend, Long startP95Ms, Long endP95Ms,
            int startRequests, int endRequests, int totalRequests, Long deltaMs, Double deltaPercent) {
    }

    /** p99Ms : comme le P99 global, null sous 100 requetes de l'etape dans l'intervalle. */
    public record StepSeries(String key, String name, String method, List<Integer> requests, List<Double> throughput,
            List<Long> p95Ms, List<Long> p99Ms, Long overallP95Ms) {
    }

    /** Erreurs d'un intervalle, pour une etape et un type d'erreur (indices dans steps / errorTypes). */
    public record ErrorPoint(int bucket, int step, int type, int count) {
    }

    public record PauseRange(double fromSeconds, double toSeconds) {
    }

    /** kind : PLATEAU, NO_PLATEAU, DEGRADATION, ERRORS, INFO. */
    public record Insight(String kind, String text) {
    }
}

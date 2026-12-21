package com.loadpilot.backend.dto.response;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;

/**
 * Une fenetre de 5 s de l'historique d'un test de stress (P2), telle qu'enregistree : identification, charge, operations
 * metier, compteurs de la V1 relus par P2, temps de reponse, requetes annexes, retard des departs, injecteur, groupes a
 * cles et photographie passive de la V1. Suffixes : _count (Count) evenements de la fenetre, Rps compte / duree reelle
 * (null pour une fenetre partielle de moins d'une seconde : voir durationMs et les comptes), Ms / Us / Pct / Mb unite ;
 * null = indisponible, avec le nombre sur lequel la valeur repose.
 */
public record StressWindowResponse(
        int windowIndex,
        long startSecond,
        long endSecond,
        long durationMs,
        boolean partial,
        Instant startedAt,
        Instant endedAt,
        long readAtSecond,
        int measuresVersion,
        Load load,
        Operations operations,
        V1Counters v1Counters,
        Latency latency,
        Auxiliary auxiliary,
        Pace pace,
        Injector injector,
        /** Resultats en echec par FailureKind ("HTTP_4XX_count"...). */
        JsonNode failuresByKind,
        /** Requetes annexes par AuxiliaryKind. */
        JsonNode auxiliaryByKind,
        /** Detail par seconde. */
        JsonNode perSecond,
        V1Snapshot v1
) {

    public record Load(Double offeredRpsMean, int loadLevelsNoted, Integer activeVirtualUsersLast, Boolean poolBehind,
            long virtualUsersStartedCount, Long inFlightMax, Long inFlightLast) {
    }

    public record Operations(long launchedCount, long throttleReplaysCount, long retriesCount, long successesCount, long failuresCount,
            long resultsCount, Double launchedRps, Double resultsRps, long httpResponsesCount, long notReceivedCount,
            long indeterminateCount) {
    }

    /** Compteurs de la V1 lus par P2 une seconde apres la fin de la fenetre (la V1, elle, les lit des sa fin : voir v1). */
    public record V1Counters(long completedCount, Double throughputRps, long responsesCount, long timeoutsCount,
            long connectionsRefusedCount, long tooManyRequestsCount, long unavailableCount) {
    }

    /** P50 / P95 / P99 a 5 % sur latencySamples ; P95 a 15 % (celui de la V1) et moyenne sur responsesCount. */
    public record Latency(long latencySamples, Long p50Ms, Long p95Ms, Long p99Ms, Long p95CoarseMs, Long avgResponseMs) {
    }

    public record Auxiliary(long launchedCount, long completedCount) {
    }

    public record Pace(long wakeupsCount, Long wakeLagP95Us, long wakeLagMaxUs, long lateTakesCount, long lateTakeMaxUs) {
    }

    /** Lectures de l'injecteur pendant la fenetre ; null sans lecture qui fournit la mesure. */
    public record Injector(int readings, Double cpuMaxPct, Double cpuMeanPct, Double machineCpuMaxPct, Long gcMsTotal, Double gcPctMax,
            Long heapUsedMaxMb) {
    }

    /**
     * Ce que la V1 a juge, au moment du jugement. status JUDGED / NOT_JUDGED (notJudgedReason) ; par critere TRUE / FALSE /
     * NOT_JUDGED, serie apres cette fenetre et raison d'un critere non juge ; entrees de la decision ; phase de la montee.
     */
    public record V1Snapshot(String status, String notJudgedReason, String phase, String limit, Long judgedAtSecond,
            Criterion responseTime, Criterion refusals, Criterion throughput, Long p95Ms, Long completedCount, Double throughputRps,
            Double refusalPct, Double offeredRps, Boolean rising, Boolean poolAtLimit, Boolean poolBehind, Long baselineP95Ms) {
    }

    public record Criterion(String verdict, Integer streak, String notJudgedReason) {
    }
}

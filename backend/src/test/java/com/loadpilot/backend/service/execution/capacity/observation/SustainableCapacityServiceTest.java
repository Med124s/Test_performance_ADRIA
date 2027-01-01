package com.loadpilot.backend.service.execution.capacity.observation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.loadpilot.backend.dto.response.StressWindowHistoryResponse;
import com.loadpilot.backend.dto.response.StressWindowResponse;
import com.loadpilot.backend.dto.response.SustainableCapacityResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Capacite soutenable sur un historique P2 deja lu (CAP-OBS) : comptes, statuts P3-ERR et P4-QI reels, etats, notes. */
class SustainableCapacityServiceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final UUID ID = UUID.randomUUID();

    /**
     * Fenetre complete : launched operations, toutes avec une reponse, reparties sur les 5 secondes du detail par seconde ;
     * failures par FailureKind ("RATE_LIMITED_count"...).
     */
    private static StressWindowResponse window(int index, double offered, long launched, long auxiliary, long p95, Map<String, Long> failures) {
        long failed = failures.values().stream().mapToLong(Long::longValue).sum();
        List<Map<String, Object>> perSecond = new ArrayList<>();
        for (int i = 0; i < 5; i++) perSecond.add(Map.of("second", index * 5L + i, "launched_count", launched / 5 + (i < launched % 5 ? 1 : 0)));
        return new StressWindowResponse(index, index * 5L, index * 5L + 5, 5000, false, Instant.EPOCH, Instant.EPOCH, index * 5L + 6, 1,
                new StressWindowResponse.Load(offered, 5, 12, false, 0, 1L, 0L),
                new StressWindowResponse.Operations(launched, 0, 0, launched - failed, failed, launched, null, null, launched, 0, 0),
                null, new StressWindowResponse.Latency(launched, 200L, p95, p95 + 50, p95, 210L), new StressWindowResponse.Auxiliary(auxiliary, auxiliary),
                null, null, JSON.valueToTree(failures), null, JSON.valueToTree(perSecond), null);
    }

    private static StressWindowResponse window(int index, double offered, long launched, long auxiliary, long p95) {
        return window(index, offered, launched, auxiliary, p95, Map.of());
    }

    private static List<StressWindowResponse> reference() {
        List<StressWindowResponse> windows = new ArrayList<>();
        for (int k = 0; k <= 7; k++) windows.add(window(k, 2.0, 10, 0, 300L + k));
        return windows;
    }

    private static SustainableCapacityResponse observe(List<StressWindowResponse> windows) {
        return SustainableCapacityService.observe(new StressWindowHistoryResponse(ID, true, "COMPLETE", true, 11L, 0L, List.of(), windows));
    }

    @Test
    void demo4Shape_endToEndThroughP3ErrAndP4Qi_neverDecisional() {
        List<StressWindowResponse> windows = reference();
        for (int k = 8; k <= 16; k++) windows.add(window(k, 5.0 * (k - 7), 25L * (k - 7), 0, 300));
        windows.add(window(17, 50.0, 243, 2, 300));
        windows.add(window(18, 55.0, 241, 32, 400));
        windows.add(window(19, 60.0, 223, 78, 2000, Map.of("NOT_SENT_count", 18L)));
        windows.add(window(20, 65.0, 325, 0, 2500));
        windows.add(window(21, 70.0, 350, 0, 3000));

        SustainableCapacityResponse r = observe(windows);
        assertThat(r.decisional()).isFalse();
        assertThat(r.label()).contains("sans effet sur le statut");
        assertThat(r.state()).isEqualTo("COMPLETE");
        assertThat(r.settings().version()).isEqualTo("CAP-2");
        assertThat(r.settings().saturationVersion()).isEqualTo(SaturationSettings.VERSION);
        assertThat(r.settings().provisional()).isTrue();
        assertThat(r.settings().errorCriterionVersion()).isEqualTo(ErrorCriterionSettings.VERSION);
        assertThat(r.settings().injectionFidelityVersion()).isEqualTo(InjectionFidelitySettings.VERSION);
        assertThat(r.referenceP95Ms()).isEqualTo(307L);
        assertThat(r.measuresVersion1()).isTrue();

        SustainableCapacityResponse.Result result = r.result();
        assertThat(result.kind()).isEqualTo("SUSTAINABLE_CAPACITY");
        assertThat(result.window()).isEqualTo(17);
        assertThat(result.windowStartSecond()).isEqualTo(85);
        assertThat(result.capacityOpsPerSecond()).isCloseTo(48.6, within(1e-9));
        assertThat(result.offeredRpsMean()).isEqualTo(50.0);
        assertThat(result.attemptsPerSecond()).isCloseTo(49.0, within(1e-9));
        assertThat(result.onsetWindow()).isEqualTo(19);
        assertThat(result.onsetStartSecond()).isEqualTo(95);
        assertThat(result.onsetOfferedRpsMean()).isEqualTo(60.0);
        assertThat(result.onsetCriteria()).containsExactly("SEVERE_LATENCY");
        assertThat(result.onsetLimitedByLoadPilot()).isTrue();
        assertThat(result.boundUnit()).isEqualTo("ATTEMPTS");
        assertThat(result.lowerBound()).isCloseTo(49.0, within(1e-9));
        assertThat(result.upperBound()).isCloseTo(60.2, within(1e-9));

        assertThat(r.excludedByInjection()).containsExactly(18, 19);
        assertThat(r.stableWindows()).containsExactly(8, 9, 10, 11, 12, 13, 14, 15, 16, 17);
        assertThat(r.windows()).hasSize(14);
        SustainableCapacityResponse.Window w19 = r.windows().get(11);
        assertThat(w19.index()).isEqualTo(19);
        assertThat(w19.operations()).as("NOT_SENT exclues").isEqualTo(205);
        assertThat(w19.severeLatency()).isEqualTo("V");
        assertThat(w19.injection()).isEqualTo("LIMITED_BY_LOADPILOT");
        assertThat(w19.errorsDegradation()).isEqualTo("F");
        assertThat(w19.stable()).isFalse();
        assertThat(w19.saturation()).as("bloc limite par LoadPilot").isEqualTo("NA");
        assertThat(r.criteria()).extracting(SustainableCapacityResponse.Criterion::criterion).contains("SATURATION");
        assertThat(r.notes()).contains(SustainableCapacityService.NOTE_MEANING, SustainableCapacityService.NOTE_SATURATION,
                SustainableCapacityService.NOTE_ATTEMPTS,
                SustainableCapacityService.NOTE_MISSING, SustainableCapacityService.NOTE_MEASURES_V1)
                .doesNotContain(SustainableCapacityService.NOTE_LOWER_BOUND, SustainableCapacityService.NOTE_SATURATION_FALLBACK);
    }

    @Test
    void fastErrorsAbove60_saturationKneeJoinsTheOnset_valueUnchanged() {
        List<StressWindowResponse> windows = reference();
        for (int k = 8; k <= 20; k++) {
            long rate = 10L * (k - 7);
            long errors = Math.max(0, 5 * rate - 300);
            windows.add(window(k, rate, 5 * rate, 0, 300, Map.of("HTTP_5XX_count", errors)));
        }
        SustainableCapacityResponse r = observe(windows);
        assertThat(r.criteria()).filteredOn(c -> c.criterion().equals("SATURATION")).singleElement().satisfies(c -> {
            assertThat(c.confirmed()).isTrue();
            assertThat(c.onsetWindow()).as("genou").isEqualTo(14);
            assertThat(c.confirmedWindow()).isEqualTo(18);
        });
        assertThat(r.result().onsetWindow()).isEqualTo(14);
        assertThat(r.result().onsetCriteria()).contains("SATURATION");
        assertThat(r.result().window()).isEqualTo(13);
        assertThat(r.result().capacityOpsPerSecond()).isCloseTo(60.0, within(1e-9));
    }

    @Test
    void window_refusalsAre429_5xxGateway_timeoutsAndRefusedConnections_operationsExcludeNotSentAndInterrupted() {
        CapacityWindow w = SustainableCapacityService.window(window(9, 20.0, 100, 7, 300, Map.of("RATE_LIMITED_count", 3L,
                "UNAVAILABLE_count", 2L, "TIMEOUT_count", 1L, "CONNECTION_REFUSED_count", 1L, "HTTP_5XX_count", 4L, "NOT_SENT_count", 2L,
                "INTERRUPTED_count", 1L)));
        assertThat(w.refusals()).isEqualTo(7);
        assertThat(w.operations()).isEqualTo(97);
        assertThat(w.launched()).isEqualTo(100);
        assertThat(w.auxiliaryLaunched()).isEqualTo(7);
        assertThat(w.latencyP95Ms()).isEqualTo(300);
        assertThat(w.latencySamples()).isEqualTo(100);
        assertThat(w.attemptsPerSecond()).isCloseTo(21.4, within(1e-9));

        StressWindowResponse bare = new StressWindowResponse(9, 45, 50, 5000, false, Instant.EPOCH, Instant.EPOCH, 51, 1, null,
                new StressWindowResponse.Operations(50, 0, 0, 50, 0, 50, null, null, 50, 0, 0), null, null, null, null, null, null, null, null,
                null);
        CapacityWindow b = SustainableCapacityService.window(bare);
        assertThat(b.offeredRpsMean()).isNull();
        assertThat(b.latencyP95Ms()).isNull();
        assertThat(b.auxiliaryLaunched()).isZero();
        assertThat(b.refusals()).isZero();
    }

    @Test
    void withoutConfirmedPoint_lowerBound_andTruncatedWhenASeriesIsUnfinished() {
        List<StressWindowResponse> windows = reference();
        for (int k = 8; k <= 10; k++) windows.add(window(k, 5.0 * (k - 7), 25L * (k - 7), 0, 300));
        SustainableCapacityResponse bound = observe(windows);
        assertThat(bound.state()).isEqualTo("COMPLETE");
        assertThat(bound.result().kind()).isEqualTo("LOWER_BOUND");
        assertThat(bound.result().window()).isEqualTo(10);
        assertThat(bound.result().capacityOpsPerSecond()).isCloseTo(15.0, within(1e-9));
        assertThat(bound.result().boundUnit()).isNull();
        assertThat(bound.notes()).contains(SustainableCapacityService.NOTE_LOWER_BOUND).doesNotContain(SustainableCapacityService.NOTE_ATTEMPTS);

        windows.add(window(11, 20.0, 100, 0, 300, Map.of("RATE_LIMITED_count", 10L)));
        SustainableCapacityResponse truncated = observe(windows);
        assertThat(truncated.state()).isEqualTo("TRUNCATED_BY_V1_STOP");
        assertThat(truncated.result().kind()).isEqualTo("NOT_CONCLUDED");
        assertThat(truncated.result().window()).isEqualTo(10);
        assertThat(truncated.notes()).contains(SustainableCapacityService.NOTE_NOT_CONCLUDED)
                .doesNotContain(SustainableCapacityService.NOTE_LOWER_BOUND);
        assertThat(truncated.criteria()).filteredOn(c -> c.criterion().equals("REFUSALS")).singleElement()
                .extracting(SustainableCapacityResponse.Criterion::unfinishedTrueWindows).isEqualTo(1);
    }

    @Test
    void statesWithoutResult_followTheErrorObservation_andAnIncompleteHistoryIsStillObserved() {
        SustainableCapacityResponse none = SustainableCapacityService.observe(
                new StressWindowHistoryResponse(ID, false, null, false, null, null, List.of(), List.of()));
        assertThat(none.state()).isEqualTo("NOT_AVAILABLE");
        assertThat(none.decisional()).isFalse();
        assertThat(none.result()).isNull();
        assertThat(none.windows()).isEmpty();

        List<StressWindowResponse> failing = new ArrayList<>();
        for (int k = 0; k <= 8; k++) failing.add(window(k, 2.0, 10, 0, 300, Map.of("HTTP_5XX_count", 10L)));
        SustainableCapacityResponse unusable = observe(failing);
        assertThat(unusable.state()).isEqualTo("BASELINE_UNUSABLE");
        assertThat(unusable.stateReason()).contains("Référence inexploitable");
        assertThat(unusable.result()).isNull();

        List<StressWindowResponse> windows = reference();
        windows.add(window(8, 5.0, 25, 0, 300));
        windows.add(window(10, 15.0, 75, 0, 300));
        SustainableCapacityResponse incomplete = SustainableCapacityService.observe(new StressWindowHistoryResponse(ID, true, "INCOMPLETE",
                false, 10L, 1L, List.of(9), windows));
        assertThat(incomplete.state()).isEqualTo("INCOMPLETE_HISTORY");
        assertThat(incomplete.stateReason()).contains("[9]");
        assertThat(incomplete.result().kind()).isEqualTo("LOWER_BOUND");
        assertThat(incomplete.result().window()).isEqualTo(10);
        assertThat(incomplete.windows().get(1).present()).isFalse();
        assertThat(incomplete.windows().get(1).severeLatency()).isEqualTo("ABSENT");
    }
}

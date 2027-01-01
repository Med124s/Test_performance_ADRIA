package com.loadpilot.backend.service.execution.capacity.observation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.loadpilot.backend.dto.response.SaturationObservationResponse;
import com.loadpilot.backend.dto.response.StressWindowHistoryResponse;
import com.loadpilot.backend.dto.response.StressWindowResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Saturation sur un historique P2 deja lu (SAT-OBS) : detail par seconde, comptes, P4-QI reel, etats et notes. */
class SaturationObservationServiceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final UUID ID = UUID.randomUUID();

    /** Fenetre k a "rate" req/s chaque seconde, reponses en 200 ms ; au-dela de cap req/s, le surplus est en 500 rapide. */
    private static StressWindowResponse window(int k, long rate, long cap) {
        long ops = 5 * rate;
        long errors = Math.max(0, ops - 5 * cap);
        List<Map<String, Object>> perSecond = new ArrayList<>();
        for (long s = 5L * k; s < 5L * k + 5; s++) perSecond.add(Map.of("second", s, "launched_count", rate, "results_count", rate));
        return new StressWindowResponse(k, 5L * k, 5L * k + 5, 5000, false, Instant.EPOCH, Instant.EPOCH, 5L * k + 6, 1,
                new StressWindowResponse.Load((double) rate, 5, 12, false, 0, rate / 5, rate / 5),
                new StressWindowResponse.Operations(ops, 0, 0, ops - errors, errors, ops, null, null, ops, 0, 0), null,
                new StressWindowResponse.Latency(ops, 200L, 300L, 320L, 300L, 200L), new StressWindowResponse.Auxiliary(0, 0), null, null,
                JSON.valueToTree(Map.of("HTTP_5XX_count", errors)), null, JSON.valueToTree(perSecond), null);
    }

    private static List<StressWindowResponse> ramp(int last, long cap) {
        List<StressWindowResponse> windows = new ArrayList<>();
        for (int k = 0; k <= last; k++) windows.add(window(k, k < 8 ? 2 : 10L * (k - 7), cap));
        return windows;
    }

    private static SaturationObservationResponse observe(List<StressWindowResponse> windows) {
        return SaturationObservationService.observe(new StressWindowHistoryResponse(ID, true, "COMPLETE", true, 21L, 0L, List.of(), windows));
    }

    @Test
    void fastErrorsAbove60_confirmedSaturation_neverDecisional() {
        SaturationObservationResponse r = observe(ramp(20, 60));
        assertThat(r.decisional()).isFalse();
        assertThat(r.label()).contains("sans effet sur le statut");
        assertThat(r.state()).isEqualTo("COMPLETE");
        assertThat(r.settings().version()).isEqualTo("SAT-1");
        assertThat(r.settings().provisional()).isTrue();
        assertThat(r.settings().minLoadVariationRps()).isEqualTo(10.0);
        assertThat(r.settings().injectionFidelityVersion()).isEqualTo(InjectionFidelitySettings.VERSION);
        assertThat(r.measuresVersion1()).isTrue();

        SaturationObservationResponse.Result result = r.result();
        assertThat(result.kind()).isEqualTo("CONFIRMED");
        assertThat(result.firstTrueWindow()).isEqualTo(16);
        assertThat(result.confirmedWindow()).isEqualTo(18);
        assertThat(result.kneeWindow()).isEqualTo(14);
        assertThat(result.kneeStartSecond()).isEqualTo(70);
        assertThat(result.kneeAlignedPresentedRps()).isCloseTo(69.6, within(1e-9));
        assertThat(result.kneeLaunchedRps()).isCloseTo(70.0, within(1e-9));
        assertThat(result.plateauTreatedRps()).isCloseTo(60.0, within(1e-9));

        SaturationObservationResponse.Window w16 = r.windows().get(8);
        assertThat(w16.index()).isEqualTo(16);
        assertThat(w16.operations()).isEqualTo(450);
        assertThat(w16.technicalErrors()).isEqualTo(150);
        assertThat(w16.treatedRps()).isCloseTo(60.0, within(1e-9));
        assertThat(w16.status()).isEqualTo("V");
        assertThat(w16.injection()).isEqualTo("NORMAL");
        assertThat(w16.queueGrowing()).isFalse();
        assertThat(r.windows().get(0).notJudgedReason()).isEqualTo("BEFORE_FIRST_BLOCK");
        assertThat(r.notes()).contains(SaturationObservationService.NOTE_MEANING, SaturationObservationService.NOTE_VARIATION,
                SaturationObservationService.NOTE_LIMITED, SaturationObservationService.NOTE_KNEE, SaturationObservationService.NOTE_HINTS,
                SaturationObservationService.NOTE_MEASURES_V1).doesNotContain(SaturationObservationService.NOTE_IN_CONFIRMATION);
    }

    @Test
    void seriesInProgressAtTheEnd_isTruncatedByV1Stop_withObservedKnee() {
        SaturationObservationResponse r = observe(ramp(16, 60));
        assertThat(r.state()).isEqualTo("TRUNCATED_BY_V1_STOP");
        assertThat(r.stateReason()).contains("1 fenêtre(s) vraie(s) sur 3");
        assertThat(r.result().kind()).isEqualTo("IN_CONFIRMATION");
        assertThat(r.result().firstTrueWindow()).isNull();
        assertThat(r.result().kneeWindow()).isEqualTo(14);
        assertThat(r.notes()).contains(SaturationObservationService.NOTE_IN_CONFIRMATION);
    }

    @Test
    void noHistory_orEndedBeforeWindow13_isNotAvailable_andAnIncompleteHistoryIsStillObserved() {
        SaturationObservationResponse none = SaturationObservationService.observe(
                new StressWindowHistoryResponse(ID, false, null, false, null, null, List.of(), List.of()));
        assertThat(none.state()).isEqualTo("NOT_AVAILABLE");
        assertThat(none.result()).isNull();
        assertThat(none.decisional()).isFalse();

        SaturationObservationResponse early = observe(ramp(12, 60));
        assertThat(early.state()).isEqualTo("NOT_AVAILABLE");
        assertThat(early.stateReason()).contains("65 s");

        List<StressWindowResponse> windows = ramp(20, 1000);
        windows.remove(15);
        SaturationObservationResponse incomplete = SaturationObservationService.observe(new StressWindowHistoryResponse(ID, true, "INCOMPLETE",
                false, 20L, 1L, List.of(15), windows));
        assertThat(incomplete.state()).isEqualTo("INCOMPLETE_HISTORY");
        assertThat(incomplete.stateReason()).contains("[15]");
        assertThat(incomplete.windows().get(7).status()).isEqualTo("ABSENT");
        assertThat(incomplete.windows().get(8).notJudgedReason()).isEqualTo("BLOCK_DATA_MISSING");
        assertThat(incomplete.result().kind()).isEqualTo("NOT_OBSERVED");
    }

    @Test
    void perSecondDetail_isReadByTestSecond_andMissingMeasuresAreUnavailable() {
        assertThat(SaturationObservationService.launchedBySecond(JSON.valueToTree(List.of(Map.of("second", 41, "launched_count", 7),
                Map.of("second", 42))))).containsExactly(Map.entry(41L, 7L));
        assertThat(SaturationObservationService.launchedBySecond(null)).isEmpty();

        StressWindowResponse bare = new StressWindowResponse(9, 45, 50, 5000, false, Instant.EPOCH, Instant.EPOCH, 51, 1, null,
                new StressWindowResponse.Operations(50, 0, 0, 48, 2, 50, null, null, 50, 0, 0), null, null, null, null, null,
                JSON.valueToTree(Map.of("NOT_SENT_count", 1, "TIMEOUT_count", 1)), null, null, null);
        SaturationWindow w = SaturationObservationService.window(bare);
        assertThat(w.operations()).isEqualTo(49);
        assertThat(w.technicalErrors()).isEqualTo(1);
        assertThat(w.avgResponseMs()).isNull();
        assertThat(w.inFlightLast()).isNull();
        assertThat(w.auxiliaryLaunched()).isZero();
    }
}

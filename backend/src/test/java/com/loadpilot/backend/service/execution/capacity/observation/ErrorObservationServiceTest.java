package com.loadpilot.backend.service.execution.capacity.observation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.loadpilot.backend.dto.response.ErrorObservationResponse;
import com.loadpilot.backend.dto.response.StressWindowHistoryResponse;
import com.loadpilot.backend.dto.response.StressWindowResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Observation du critere d'erreurs sur un historique P2 deja lu : etats, comptes, points, notes (P3-ERR). */
class ErrorObservationServiceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final UUID ID = UUID.randomUUID();

    /** Fenetre P2 : resultats, reussites, reponses HTTP et echecs par nature ; v1 et mesures annexes sans importance ici. */
    private static StressWindowResponse window(int index, boolean partial, long results, long successes, long responses,
            Map<String, Long> failures, long throttleReplays, int measuresVersion) {
        Map<String, Long> byKind = new LinkedHashMap<>();
        for (String kind : List.of("HTTP_4XX", "HTTP_5XX", "RATE_LIMITED", "UNAVAILABLE", "TIMEOUT", "CONNECTION_REFUSED", "DNS", "TLS",
                "NETWORK_OTHER", "ASSERTION", "INTERRUPTED", "NOT_SENT")) {
            byKind.put(kind + "_count", failures.getOrDefault(kind, 0L));
        }
        return new StressWindowResponse(index, index * 5L, index * 5L + 5, 5000, partial, Instant.EPOCH, Instant.EPOCH, index * 5L + 6,
                measuresVersion, new StressWindowResponse.Load(index * 1.0, 5, 3, false, 0, 1L, 0L),
                new StressWindowResponse.Operations(results, throttleReplays, 0, successes, results - successes, results, null, null,
                        responses, 0, 0),
                null, null, null, null, null, JSON.valueToTree(byKind), null, null, null);
    }

    private static StressWindowResponse clean(int index, long results) {
        return window(index, false, results, results, results, Map.of(), 0, 1);
    }

    private static StressWindowResponse withServerErrors(int index, long results, long errors) {
        return window(index, false, results, results - errors, results, Map.of("HTTP_5XX", errors), 0, 1);
    }

    /** Fenetres 0 a 7 propres (10 resultats chacune), puis "after". */
    private static List<StressWindowResponse> baselineThen(StressWindowResponse... after) {
        List<StressWindowResponse> windows = new ArrayList<>();
        for (int k = 0; k <= 7; k++) windows.add(clean(k, 10));
        windows.addAll(List.of(after));
        return windows;
    }

    private static StressWindowHistoryResponse history(boolean complete, List<StressWindowResponse> windows, List<Integer> missing) {
        return new StressWindowHistoryResponse(ID, true, complete ? "COMPLETE" : "INCOMPLETE", complete, (long) windows.size(), 0L,
                missing, windows);
    }

    private static ErrorObservationResponse observe(List<StressWindowResponse> windows) {
        return ErrorObservationService.observe(history(true, windows, List.of()));
    }

    @Test
    void failureLikeR4_isObserved_neverDecisional() {
        ErrorObservationResponse o = observe(baselineThen(clean(8, 25), clean(9, 25), withServerErrors(10, 25, 10),
                withServerErrors(11, 25, 10), withServerErrors(12, 25, 10)));
        assertThat(o.decisional()).isFalse();
        assertThat(o.label()).contains("sans effet sur le statut");
        assertThat(o.state()).isEqualTo("COMPLETE");
        assertThat(o.reference()).isEqualTo(new ErrorObservationResponse.Reference(2, 7, 0, 60, 60, 60, 1 / 62.0, false));
        assertThat(o.windows()).extracting(ErrorObservationResponse.Window::degradation).containsExactly("F", "F", "V", "V", "V");
        assertThat(o.degradation()).isEqualTo(new ErrorObservationResponse.Point(true, 10, 12, 50L, 10.0, 0));
        assertThat(o.failure()).isEqualTo(new ErrorObservationResponse.Point(true, 10, 12, 50L, 10.0, 0));
        assertThat(o.judgedWindows()).isEqualTo(5);
        assertThat(o.guaranteeApplicable()).isTrue();
    }

    @Test
    void settingsAreEchoed_provisional_withTheirVersion() {
        ErrorObservationResponse.Settings s = observe(baselineThen(clean(8, 25))).settings();
        assertThat(s.version()).isEqualTo("P3-ERR-1");
        assertThat(s.provisional()).isTrue();
        assertThat(s.scale()).isEqualTo("LOGIT");
        assertThat(s.variance()).isEqualTo("NULL_HYPOTHESIS");
        assertThat(s.kappa()).isEqualTo(4.0);
        assertThat(s.tau()).isEqualTo(0.1);
        assertThat(s.alpha()).isEqualTo(0.01);
        assertThat(s.maxJudgedWindows()).isEqualTo(712);
        assertThat(s.zStar()).isCloseTo(4.1884, within(1e-4));
        assertThat(s.a2Test()).isEqualTo("BINOMIAL_TAIL");
    }

    @Test
    void operationsExcludeNotSentAndInterrupted_andOnlyTechnicalErrorsCount() {
        // 40 resultats : 5 NOT_SENT, 3 INTERRUPTED, 4 HTTP_4XX (fonctionnels), 6 TIMEOUT et 2 HTTP_5XX (techniques).
        StressWindowResponse w = window(8, false, 40, 20, 26,
                Map.of("NOT_SENT", 5L, "INTERRUPTED", 3L, "HTTP_4XX", 4L, "TIMEOUT", 6L, "HTTP_5XX", 2L), 0, 2);
        ErrorWindow e = ErrorObservationService.window(w);
        assertThat(e.operations()).isEqualTo(32);
        assertThat(e.technicalErrors()).isEqualTo(8);
        assertThat(e.measuresVersion()).isEqualTo(2);
    }

    @Test
    void withoutHistory_orEndedBefore40Seconds_isNotAvailable() {
        ErrorObservationResponse none = ErrorObservationService.observe(
                new StressWindowHistoryResponse(ID, false, null, false, null, null, List.of(), List.of()));
        assertThat(none.state()).isEqualTo("NOT_AVAILABLE");
        assertThat(none.decisional()).isFalse();
        assertThat(none.windows()).isEmpty();

        List<StressWindowResponse> short_ = new ArrayList<>();
        for (int k = 0; k <= 6; k++) short_.add(clean(k, 10));
        assertThat(observe(short_).state()).isEqualTo("NOT_AVAILABLE");
    }

    @Test
    void missingOrPartialReferenceWindow_givesNoVerdict() {
        List<StressWindowResponse> windows = baselineThen(clean(8, 25));
        windows.remove(4);
        ErrorObservationResponse o = ErrorObservationService.observe(history(false, windows, List.of(4)));
        assertThat(o.state()).isEqualTo("INCOMPLETE_HISTORY");
        assertThat(o.stateReason()).contains("Fenêtre 4");
        assertThat(o.windows()).isEmpty();

        List<StressWindowResponse> partial = baselineThen(clean(8, 25));
        partial.set(5, window(5, true, 10, 10, 10, Map.of(), 0, 1));
        assertThat(observe(partial).state()).isEqualTo("INCOMPLETE_HISTORY");
    }

    @Test
    void referenceUnusable_underThirtyResponses_orUnderNinetyPercentSuccesses() {
        List<StressWindowResponse> few = new ArrayList<>();
        for (int k = 0; k <= 7; k++) few.add(clean(k, 4));
        few.add(clean(8, 25));
        ErrorObservationResponse o = observe(few);
        assertThat(o.state()).isEqualTo("BASELINE_UNUSABLE");
        assertThat(o.windows()).isEmpty();

        List<StressWindowResponse> failing = new ArrayList<>();
        for (int k = 0; k <= 7; k++) failing.add(window(k, false, 10, 8, 10, Map.of("HTTP_4XX", 2L), 0, 1));
        failing.add(clean(8, 25));
        assertThat(observe(failing).state()).as("80 % de reussites").isEqualTo("BASELINE_UNUSABLE");
    }

    @Test
    void stoppedDuringASeries_isTruncated() {
        ErrorObservationResponse o = observe(baselineThen(clean(8, 25), withServerErrors(9, 25, 10), withServerErrors(10, 25, 10)));
        assertThat(o.state()).isEqualTo("TRUNCATED_BY_V1_STOP");
        assertThat(o.degradation()).isEqualTo(new ErrorObservationResponse.Point(false, null, null, null, null, 2));
    }

    @Test
    void incompleteHistory_isStillObserved_absentWindowsResetTheSeries() {
        List<StressWindowResponse> windows = baselineThen(withServerErrors(8, 25, 10), withServerErrors(9, 25, 10),
                withServerErrors(11, 25, 10), withServerErrors(12, 25, 10), withServerErrors(13, 25, 10));
        ErrorObservationResponse o = ErrorObservationService.observe(history(false, windows, List.of(10)));
        assertThat(o.state()).isEqualTo("INCOMPLETE_HISTORY");
        assertThat(o.windows()).extracting(ErrorObservationResponse.Window::degradation).containsExactly("V", "V", "ABSENT", "V", "V", "V");
        assertThat(o.windows().get(2).operations()).isNull();
        assertThat(o.degradation().onsetWindow()).isEqualTo(11);
        assertThat(o.degradation().confirmedWindow()).isEqualTo(13);
    }

    @Test
    void notes_mentionTheUnenrichedReference_theVersion1Measures_andTheGuaranteeLimit() {
        ErrorObservationResponse o = observe(baselineThen(clean(8, 25)));
        assertThat(o.measuresVersion1()).isTrue();
        assertThat(o.notes()).contains(ErrorObservationService.NOTE_PROVISIONAL, ErrorObservationService.NOTE_REFERENCE,
                ErrorObservationService.NOTE_MEASURES_V1);

        List<StressWindowResponse> windows = baselineThen();
        for (int k = 8; k <= 8 + 712; k++) windows.add(window(k, false, 25, 25, 25, Map.of(), 0, 2));
        for (int k = 0; k <= 7; k++) windows.set(k, window(k, false, 10, 10, 10, Map.of(), 0, 2));
        ErrorObservationResponse longRun = observe(windows);
        assertThat(longRun.judgedWindows()).isEqualTo(713);
        assertThat(longRun.guaranteeApplicable()).isFalse();
        assertThat(longRun.measuresVersion1()).isFalse();
        assertThat(longRun.notes()).contains(ErrorObservationService.NOTE_GUARANTEE).doesNotContain(ErrorObservationService.NOTE_MEASURES_V1);
    }
}

package com.loadpilot.backend.service.execution.capacity.observation;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.loadpilot.backend.dto.response.InjectionFidelityResponse;
import com.loadpilot.backend.dto.response.StressWindowHistoryResponse;
import com.loadpilot.backend.dto.response.StressWindowResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Fidelite d'injection sur un historique P2 deja lu (P4-QI) : comptes, etats, notes, lecture des mesures annexes. */
class InjectionFidelityServiceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final UUID ID = UUID.randomUUID();

    private static StressWindowResponse window(int index, double offered, long launched, long notSent, long auxiliary, int version) {
        return new StressWindowResponse(index, index * 5L, index * 5L + 5, 5000, false, Instant.EPOCH, Instant.EPOCH, index * 5L + 6, version,
                new StressWindowResponse.Load(offered, 5, 12, false, 0, 1L, 0L),
                new StressWindowResponse.Operations(launched, 0, 0, launched - notSent, notSent, launched, null, null, launched - notSent, 0, 0),
                null, new StressWindowResponse.Latency(launched, 200L, index <= 7 ? 300L + index : 900L, 950L, 300L, 210L),
                new StressWindowResponse.Auxiliary(auxiliary, auxiliary), new StressWindowResponse.Pace(5, 15_000L, 20_000L, 7, 3_000L),
                new StressWindowResponse.Injector(2, 4.3, 3.0, 20.0, 5L, 0.4, 300L),
                JSON.valueToTree(Map.of("NOT_SENT_count", notSent)), null, null, null);
    }

    private static List<StressWindowResponse> history(StressWindowResponse... after) {
        List<StressWindowResponse> windows = new ArrayList<>();
        for (int k = 0; k <= 7; k++) windows.add(window(k, 2.0, 10, 0, 0, 1));
        windows.addAll(List.of(after));
        return windows;
    }

    @Test
    void demo4Shape_limitedByLoadPilot_neverDecisional_withCausesAndNotSent() {
        InjectionFidelityResponse r = InjectionFidelityService.observe(new StressWindowHistoryResponse(ID, true, "COMPLETE", true, 11L, 0L,
                List.of(), history(window(8, 5.0, 24, 0, 4, 1), window(18, 55.0, 241, 0, 32, 1), window(19, 60.0, 223, 18, 78, 1))));
        assertThat(r.decisional()).isFalse();
        assertThat(r.label()).contains("sans effet sur le statut");
        assertThat(r.state()).isEqualTo("COMPLETE");
        assertThat(r.settings().version()).isEqualTo("P4-QI-1");
        assertThat(r.settings().provisional()).isTrue();
        assertThat(r.referenceP95Ms()).as("plus haut P95 des fenetres 2 a 7").isEqualTo(307L);
        assertThat(r.wakeLagThresholdUs()).isEqualTo(30_700);
        assertThat(r.measuresVersion1()).isTrue();
        assertThat(r.notes()).contains(InjectionFidelityService.NOTE_MEANING, InjectionFidelityService.NOTE_LAUNCHED,
                InjectionFidelityService.NOTE_TRANSITION, InjectionFidelityService.NOTE_MEASURES_V1);

        InjectionFidelityResponse.Window w19 = r.windows().get(10);
        assertThat(w19.index()).isEqualTo(19);
        assertThat(w19.status()).isEqualTo("LIMITED_BY_LOADPILOT");
        assertThat(w19.expectedOperations()).isEqualTo(300.0);
        assertThat(w19.launchedOperations()).isEqualTo(223);
        assertThat(w19.notSent()).isEqualTo(18);
        assertThat(w19.auxiliaryLaunched()).isEqualTo(78);
        assertThat(w19.lateTakes()).isEqualTo(7);
        assertThat(w19.poolBehind()).isFalse();
        assertThat(w19.wakeLagHigh()).isFalse();

        InjectionFidelityResponse.Window w8 = r.windows().get(8);
        assertThat(w8.transition()).isTrue();
        assertThat(w8.status()).isEqualTo("NORMAL");
        assertThat(r.windows().get(3).notJudgedReason()).isEqualTo("TOO_FEW_EXPECTED");

        assertThat(r.summary().judgedWindows()).isEqualTo(3);
        assertThat(r.summary().limitedWindows()).isEqualTo(2);
        assertThat(r.summary().firstLimitedWindow()).isEqualTo(18);
        assertThat(r.summary().minQiWindow()).isEqualTo(19);
    }

    @Test
    void withoutHistory_isNotAvailable_andAnIncompleteHistoryIsStillObserved() {
        InjectionFidelityResponse none = InjectionFidelityService.observe(
                new StressWindowHistoryResponse(ID, false, null, false, null, null, List.of(), List.of()));
        assertThat(none.state()).isEqualTo("NOT_AVAILABLE");
        assertThat(none.decisional()).isFalse();
        assertThat(none.windows()).isEmpty();
        assertThat(none.summary()).isNull();

        InjectionFidelityResponse incomplete = InjectionFidelityService.observe(new StressWindowHistoryResponse(ID, true, "INCOMPLETE", false,
                10L, 1L, List.of(9), history(window(8, 5.0, 25, 0, 0, 2), window(10, 15.0, 75, 0, 0, 2))));
        assertThat(incomplete.state()).isEqualTo("INCOMPLETE_HISTORY");
        assertThat(incomplete.stateReason()).contains("[9]");
        assertThat(incomplete.windows()).hasSize(10);
        assertThat(incomplete.summary().judgedWindows()).isEqualTo(2);
    }

    @Test
    void windowsAreReadInIndexOrder_andMissingAnnexMeasuresAreUnavailable() {
        StressWindowResponse bare = new StressWindowResponse(9, 45, 50, 5000, false, Instant.EPOCH, Instant.EPOCH, 51, 1, null,
                new StressWindowResponse.Operations(50, 0, 0, 50, 0, 50, null, null, 50, 0, 0), null, null, null, null, null, null, null, null,
                null);
        InjectionWindow w = InjectionFidelityService.window(bare);
        assertThat(w.offeredRpsMean()).isNull();
        assertThat(w.loadLevelsNoted()).isZero();
        assertThat(w.wakeLagP95Us()).isNull();
        assertThat(w.injectorCpuMaxPct()).isNull();
        assertThat(w.notSent()).isZero();

        List<StressWindowResponse> shuffled = history(window(9, 10.0, 50, 0, 0, 1), window(8, 5.0, 25, 0, 0, 1));
        InjectionFidelityResponse r = InjectionFidelityService.observe(new StressWindowHistoryResponse(ID, true, "COMPLETE", true, 10L, 0L,
                List.of(), shuffled));
        assertThat(r.windows()).extracting(InjectionFidelityResponse.Window::index).containsExactly(0, 1, 2, 3, 4, 5, 6, 7, 8, 9);
    }
}

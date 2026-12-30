package com.loadpilot.backend.service.execution.capacity.observation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.loadpilot.backend.service.execution.capacity.observation.InjectionFidelity.NotJudged;
import com.loadpilot.backend.service.execution.capacity.observation.InjectionFidelity.Status;
import com.loadpilot.backend.service.execution.capacity.observation.InjectionFidelity.WindowResult;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Fidelite d'injection observee (P4-QI) : statut d'une fenetre, tolerance, indices de cause, synthese. */
class InjectionFidelityTest {

    private static final long THRESHOLD_US = 30_800;

    private static InjectionWindow window(int index, double offered, long launched) {
        return new InjectionWindow(index, index * 5L, 5000, false, launched, offered, 5, 0, 0, false, 10, 0, 15_000L, 2.0, 0.5, 300L, 1);
    }

    @Test
    void demo4Window19_loadPilotSentOnly74Percent_isLimitedByLoadPilot() {
        // Demo 4 (Session + CSRF), fenetre 19 : 60 req/s offertes, 300 attendues, 223 lancees.
        WindowResult r = InjectionFidelity.judge(window(19, 60.0, 223), THRESHOLD_US);
        assertThat(r.expected()).isEqualTo(300.0);
        assertThat(r.qi()).isCloseTo(0.7433, within(1e-4));
        assertThat(r.status()).isEqualTo(Status.LIMITED_BY_LOADPILOT);
        assertThat(r.transition()).isFalse();
    }

    @Test
    void limitedThreshold_isNinetyFivePercentMinusOneOperation() {
        // 300 attendues : limitee sous 0,95 x 300 - 1 = 284.
        assertThat(InjectionFidelity.judge(window(20, 60.0, 284), THRESHOLD_US).status()).isEqualTo(Status.NORMAL);
        assertThat(InjectionFidelity.judge(window(20, 60.0, 283), THRESHOLD_US).status()).isEqualTo(Status.LIMITED_BY_LOADPILOT);
    }

    @Test
    void transitionWindow8_oneOperationShort_isNormal_withTheTransitionMention() {
        // Demo 5, fenetre 8 : 40 attendues, 37 lancees (0,925) ; 37 n'est pas < 0,95 x 40 - 1 = 37.
        WindowResult r = InjectionFidelity.judge(window(8, 8.0, 37), THRESHOLD_US);
        assertThat(r.qi()).isCloseTo(0.925, within(1e-12));
        assertThat(r.status()).isEqualTo(Status.NORMAL);
        assertThat(r.transition()).isTrue();
    }

    @Test
    void catchUp_aboveOneHundredFivePercentPlusOneOperation() {
        assertThat(InjectionFidelity.judge(window(20, 20.0, 106), THRESHOLD_US).status()).isEqualTo(Status.NORMAL);
        assertThat(InjectionFidelity.judge(window(20, 20.0, 107), THRESHOLD_US).status()).isEqualTo(Status.CATCH_UP);
    }

    @Test
    void windowsNotJudged_partial_missingLoadLevels_tooFewExpected() {
        InjectionWindow partial = new InjectionWindow(30, 150, 1400, true, 5, 10.0, 2, 0, 0, false, 3, 0, null, null, null, null, 1);
        InjectionWindow fourLevels = new InjectionWindow(30, 150, 5000, false, 40, 10.0, 4, 0, 0, false, 3, 0, null, null, null, null, 1);
        InjectionWindow noLevel = new InjectionWindow(30, 150, 5000, false, 40, null, 0, 0, 0, null, null, 0, null, null, null, null, 1);
        assertThat(InjectionFidelity.judge(partial, THRESHOLD_US).notJudged()).isEqualTo(NotJudged.PARTIAL_WINDOW);
        assertThat(InjectionFidelity.judge(fourLevels, THRESHOLD_US).notJudged()).isEqualTo(NotJudged.LOAD_LEVELS_MISSING);
        WindowResult none = InjectionFidelity.judge(noLevel, THRESHOLD_US);
        assertThat(none.notJudged()).isEqualTo(NotJudged.LOAD_LEVELS_MISSING);
        assertThat(none.qi()).isNull();
        WindowResult reference = InjectionFidelity.judge(window(5, 2.0, 10), THRESHOLD_US);
        assertThat(reference.notJudged()).as("10 attendues < 20").isEqualTo(NotJudged.TOO_FEW_EXPECTED);
        assertThat(reference.status()).isEqualTo(Status.NOT_JUDGED);
        assertThat(reference.qi()).as("Qi donne meme non juge").isEqualTo(1.0);
    }

    @Test
    void hints_wakeLagThresholdFromTheReference_cpu_gc_notSent_auxiliary() {
        assertThat(InjectionFidelity.wakeLagThresholdUs(308L)).isEqualTo(30_800);
        // 0,10 x 307 x 1 000 vaut 30 700,000000000004 en double : le calcul en entiers donne exactement 30 700.
        assertThat(InjectionFidelity.wakeLagThresholdUs(307L)).isEqualTo(30_700);
        assertThat(InjectionFidelity.wakeLagThresholdUs(3071L)).isEqualTo(307_100);
        assertThat(InjectionFidelity.wakeLagThresholdUs(100L)).as("plancher de 20 ms").isEqualTo(20_000);
        assertThat(InjectionFidelity.wakeLagThresholdUs(null)).isEqualTo(20_000);

        InjectionWindow busy = new InjectionWindow(19, 95, 5000, false, 223, 60.0, 5, 3, 78, false, 69, 28, 31_000L, 85.0, 10.5, 1433L, 1);
        InjectionFidelity.Hints h = InjectionFidelity.judge(busy, THRESHOLD_US).hints();
        assertThat(h.wakeLagHigh()).isTrue();
        assertThat(h.injectorCpuHigh()).isTrue();
        assertThat(h.gcHigh()).isTrue();
        assertThat(h.lateTakes()).isEqualTo(28);
        assertThat(h.auxiliaryLaunched()).isEqualTo(78);
        assertThat(h.notSent()).isEqualTo(3);
        assertThat(h.poolBehind()).isFalse();
        assertThat(h.activeVirtualUsersLast()).isEqualTo(69);

        InjectionWindow unknown = new InjectionWindow(19, 95, 5000, false, 223, 60.0, 5, 0, 0, null, null, 0, null, null, null, null, 1);
        InjectionFidelity.Hints u = InjectionFidelity.judge(unknown, THRESHOLD_US).hints();
        assertThat(u.wakeLagHigh()).isNull();
        assertThat(u.injectorCpuHigh()).isNull();
        assertThat(u.gcHigh()).isNull();
    }

    @Test
    void summary_overDemo4ShapedWindows_referenceP95FromWindows2to7() {
        List<InjectionWindow> windows = List.of(
                new InjectionWindow(2, 10, 5000, false, 10, 2.0, 5, 0, 0, false, 1, 0, 15_000L, 0.5, 0.1, 290L, 1),
                new InjectionWindow(7, 35, 5000, false, 10, 2.0, 5, 0, 0, false, 1, 0, 15_000L, 0.5, 0.1, 308L, 1),
                window(17, 50.0, 243), window(18, 55.0, 241), window(19, 60.0, 223), window(21, 70.0, 342));
        InjectionFidelity.Result r = InjectionFidelity.analyze(windows);
        assertThat(r.referenceP95Ms()).isEqualTo(308L);
        assertThat(r.wakeLagThresholdUs()).isEqualTo(30_800);
        assertThat(r.windows()).extracting(WindowResult::status).containsExactly(Status.NOT_JUDGED, Status.NOT_JUDGED, Status.NORMAL,
                Status.LIMITED_BY_LOADPILOT, Status.LIMITED_BY_LOADPILOT, Status.NORMAL);
        InjectionFidelity.Summary s = r.summary();
        assertThat(s.judgedWindows()).isEqualTo(4);
        assertThat(s.overallQi()).isCloseTo((243 + 241 + 223 + 342) / (250.0 + 275 + 300 + 350), within(1e-12));
        assertThat(s.minQi()).isCloseTo(223 / 300.0, within(1e-12));
        assertThat(s.minQiWindow()).isEqualTo(19);
        assertThat(s.limitedWindows()).isEqualTo(2);
        assertThat(s.firstLimitedWindow()).isEqualTo(18);
        assertThat(s.catchUpWindows()).isZero();
    }

    @Test
    void summary_withoutJudgedWindow_hasNoQi() {
        InjectionFidelity.Summary s = InjectionFidelity.analyze(List.of(window(3, 2.0, 10))).summary();
        assertThat(s.judgedWindows()).isZero();
        assertThat(s.overallQi()).isNull();
        assertThat(s.minQi()).isNull();
        assertThat(s.firstLimitedWindow()).isNull();
    }
}

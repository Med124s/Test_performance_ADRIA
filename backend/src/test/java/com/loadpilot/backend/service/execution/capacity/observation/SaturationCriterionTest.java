package com.loadpilot.backend.service.execution.capacity.observation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.loadpilot.backend.service.execution.capacity.observation.SaturationCriterion.Kind;
import com.loadpilot.backend.service.execution.capacity.observation.SaturationCriterion.Reason;
import com.loadpilot.backend.service.execution.capacity.observation.SaturationCriterion.Status;
import com.loadpilot.backend.service.execution.capacity.observation.SaturationCriterion.WindowResult;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Critere de saturation en observation (SAT-OBS) : alignement, statuts, series, genou, plateau et indices. */
class SaturationCriterionTest {

    /**
     * Montee synthetique : 2 req/s jusqu'a 40 s, puis 10 x (k - 7) req/s pendant la fenetre k ; reponses en 200 ms ; au-dela
     * de "cap" req/s, le surplus est en erreur technique (debit traite plafonne a cap).
     */
    private static final class Run {
        final Map<Integer, SaturationWindow> windows = new HashMap<>();
        final Map<Long, Long> launched = new HashMap<>();
        final Map<Integer, InjectionFidelity.Status> injection = new HashMap<>();
        final int last;

        Run(int cap, int last) {
            this.last = last;
            for (int k = 0; k <= last; k++) {
                long rate = k < 8 ? 2 : 10L * (k - 7);
                for (long s = 5L * k; s < 5L * k + 5; s++) launched.put(s, rate);
                long ops = 5 * rate;
                windows.put(k, new SaturationWindow(k, 5L * k, 5000, false, ops, Math.max(0, ops - 5L * cap), ops, 0, 200L, rate / 5));
                injection.put(k, InjectionFidelity.Status.NORMAL);
            }
        }

        SaturationCriterion.Result analyze() {
            return SaturationCriterion.analyze(windows, launched, injection, last);
        }
    }

    private static WindowResult at(SaturationCriterion.Result r, int index) {
        return r.windows().stream().filter(w -> w.index() == index).findFirst().orElseThrow();
    }

    @Test
    void alignedPresentedLoad_isShiftedByTheMeanResponseTime_proRata() {
        Map<Long, Long> launched = Map.of(9L, 10L, 10L, 20L, 11L, 20L, 12L, 20L, 13L, 20L, 14L, 20L);
        SaturationWindow w = new SaturationWindow(2, 10, 5000, false, 100, 0, 100, 0, 500L, null);
        assertThat(SaturationCriterion.alignedPresentedRps(w, launched)).as("[9,5 ; 14,5[ : 0,5 x 10 + 4 x 20 + 0,5 x 20")
                .isCloseTo(19.0, within(1e-12));
        SaturationWindow noResponse = new SaturationWindow(2, 10, 5000, false, 0, 0, 100, 0, null, null);
        assertThat(SaturationCriterion.alignedPresentedRps(noResponse, launched)).isCloseTo(20.0, within(1e-12));
        assertThat(SaturationCriterion.alignedPresentedRps(new SaturationWindow(2, 10, 0, true, 0, 0, 0, 0, null, null), launched)).isNull();
    }

    @Test
    void ols_slopeAndStandardError() {
        double[] fit = SaturationCriterion.ols(new double[] {1, 2, 3, 4}, new double[] {2, 4, 6, 8});
        assertThat(fit[1]).isCloseTo(2.0, within(1e-12));
        assertThat(fit[2]).isCloseTo(0.0, within(1e-12));
        double[] noisy = SaturationCriterion.ols(new double[] {1, 2, 3, 4}, new double[] {1, 3, 2, 4});
        assertThat(noisy[1]).isCloseTo(0.8, within(1e-12));
        assertThat(noisy[2]).as("racine de (1,8 / 2) / 5").isCloseTo(Math.sqrt(0.18), within(1e-12));
    }

    @Test
    void plateauAt60_confirmedIn18_kneeIn14_plateau60() {
        SaturationCriterion.Result r = new Run(60, 20).analyze();
        assertThat(at(r, 13).status()).isEqualTo(Status.F);
        assertThat(at(r, 14).slope()).isCloseTo(0.857, within(1e-3));
        assertThat(at(r, 14).efficiency()).isCloseTo(60 / 69.6, within(1e-9));
        assertThat(at(r, 14).status()).as("efficacite < 0,9 mais pente >= 0,5").isEqualTo(Status.F);
        assertThat(at(r, 15).status()).isEqualTo(Status.F);
        assertThat(at(r, 16).slope()).isCloseTo(0.371, within(1e-3));
        assertThat(at(r, 16).status()).isEqualTo(Status.V);

        assertThat(r.kind()).isEqualTo(Kind.CONFIRMED);
        assertThat(r.series().onsetWindow()).isEqualTo(16);
        assertThat(r.series().confirmedWindow()).isEqualTo(18);
        assertThat(r.knee().hingeWindow()).isEqualTo(13);
        assertThat(r.knee().kneeWindow()).as("premiere fenetre apres la rupture de pente").isEqualTo(14);
        assertThat(r.knee().slopeBefore()).isCloseTo(1.0, within(0.01));
        assertThat(r.knee().slopeAfter()).isCloseTo(0.0, within(0.01));
        assertThat(r.knee().plateauTreatedRps()).isCloseTo(60.0, within(1e-9));
        assertThat(r.knee().plateauTo()).isEqualTo(18);
        assertThat(r.knee().points()).isEqualTo(11);
    }

    @Test
    void statusesBeforeTheFirstBlock_andLoadVariationTooSmall_areNotApplicable() {
        Run run = new Run(1000, 20);
        SaturationCriterion.Result r = run.analyze();
        assertThat(at(r, 12).status()).isEqualTo(Status.NA);
        assertThat(at(r, 12).reason()).isEqualTo(Reason.BEFORE_FIRST_BLOCK);
        assertThat(r.kind()).isEqualTo(Kind.NOT_OBSERVED);
        assertThat(r.knee()).isNull();
        assertThat(r.judgedWindows()).isEqualTo(8);

        for (int k = 14; k <= 20; k++) {
            for (long s = 5L * k; s < 5L * k + 5; s++) run.launched.put(s, 70L);
            run.windows.put(k, new SaturationWindow(k, 5L * k, 5000, false, 350, 0, 350, 0, 200L, 14L));
        }
        SaturationCriterion.Result hold = run.analyze();
        assertThat(at(hold, 20).status()).as("maintien : la charge ne varie plus").isEqualTo(Status.NA);
        assertThat(at(hold, 20).reason()).isEqualTo(Reason.LOAD_VARIATION_TOO_SMALL);
        assertThat(at(hold, 20).loadVariationRps()).isCloseTo(0.0, within(1e-9));
    }

    @Test
    void highLoad_isStillJudged_withoutTheTwentyPercentTerm() {
        Run run = new Run(1000, 60);
        WindowResult w60 = at(run.analyze(), 60);
        assertThat(w60.alignedPresentedRps()).as("charge moyenne du bloc ~ 505 req/s, variation 50").isGreaterThan(500);
        assertThat(w60.loadVariationRps()).isCloseTo(50.0, within(1e-9));
        assertThat(w60.status()).isEqualTo(Status.F);
    }

    @Test
    void blockDataMissing_comesBeforeLimitedByLoadPilot() {
        Run run = new Run(60, 20);
        run.injection.put(15, InjectionFidelity.Status.LIMITED_BY_LOADPILOT);
        run.windows.put(17, new SaturationWindow(17, 85, 5000, false, 19, 0, 19, 0, 200L, 4L));
        SaturationCriterion.Result r = run.analyze();
        assertThat(at(r, 15).reason()).isEqualTo(Reason.LIMITED_BY_LOADPILOT);
        assertThat(at(r, 16).reason()).isEqualTo(Reason.LIMITED_BY_LOADPILOT);
        assertThat(at(r, 17).status()).isEqualTo(Status.DM);
        assertThat(at(r, 17).reason()).as("fenetre maigre dans le bloc : DM avant NA").isEqualTo(Reason.BLOCK_DATA_MISSING);
        for (int k = 18; k <= 20; k++) assertThat(at(r, k).reason()).as("fenetre " + k).isEqualTo(Reason.BLOCK_DATA_MISSING);
    }

    @Test
    void limitedWindows_neverProduceAFalsePlateau_demo4Shape() {
        Run run = new Run(1000, 21);
        for (int k = 18; k <= 21; k++) {
            run.injection.put(k, InjectionFidelity.Status.LIMITED_BY_LOADPILOT);
            long ops = 5L * (10 * (k - 7)) * 3 / 4;
            run.windows.put(k, new SaturationWindow(k, 5L * k, 5000, false, ops, 0, ops, 80, 600L + 300 * (k - 18), 40L * (k - 16)));
        }
        SaturationCriterion.Result r = run.analyze();
        for (int k = 18; k <= 21; k++) assertThat(at(r, k).status()).as("fenetre " + k).isEqualTo(Status.NA);
        assertThat(r.kind()).isEqualTo(Kind.NOT_OBSERVED);
        assertThat(at(r, 21).queueGrowing()).as("temps passe dans le systeme en hausse").isTrue();
        assertThat(at(r, 21).auxiliaryToConfirm()).isTrue();
    }

    @Test
    void seriesInProgressAtTheEnd_isInConfirmation_withObservedKneeAndPlateau() {
        SaturationCriterion.Result r = new Run(60, 16).analyze();
        assertThat(r.kind()).isEqualTo(Kind.IN_CONFIRMATION);
        assertThat(r.series().unfinishedTrueWindows()).isEqualTo(1);
        assertThat(r.knee().kneeWindow()).isEqualTo(14);
        assertThat(r.knee().plateauTo()).isEqualTo(16);
        assertThat(r.knee().plateauTreatedRps()).isCloseTo(60.0, within(1e-9));
    }

    @Test
    void absentWindow_resetsTheSeries_andTooFewPointsGiveNoKnee() {
        Run run = new Run(60, 20);
        run.windows.remove(17);
        SaturationCriterion.Result r = run.analyze();
        assertThat(at(r, 17).status()).isEqualTo(Status.ABSENT);
        assertThat(at(r, 18).status()).as("bloc incomplet").isEqualTo(Status.DM);
        assertThat(r.kind()).as("16 vraie, 17 absente : la serie repart ; 18 a 20 non jugees").isEqualTo(Kind.NOT_OBSERVED);

        Map<Integer, SaturationWindow> few = new HashMap<>();
        for (int k = 8; k <= 11; k++) few.put(k, run.windows.get(k));
        assertThat(SaturationCriterion.knee(few, run.launched, run.injection, 11)).as("4 points").isNull();
    }

    @Test
    void healthyRamp_queueHintFalse_evenThoughInFlightRisesWithTheLoad() {
        SaturationCriterion.Result r = new Run(1000, 20).analyze();
        for (int k = 13; k <= 20; k++) {
            assertThat(at(r, k).queueGrowing()).as("fenetre " + k).isFalse();
            assertThat(at(r, k).auxiliaryToConfirm()).isFalse();
        }
    }

    @Test
    void auxiliaryGuard_floorAndVariation() {
        SaturationWindow low = new SaturationWindow(13, 65, 5000, false, 100, 0, 100, 0, 200L, 4L);
        SaturationWindow fourPercent = new SaturationWindow(14, 70, 5000, false, 100, 0, 96, 4, 200L, 4L);
        SaturationWindow tenPercent = new SaturationWindow(15, 75, 5000, false, 100, 0, 90, 10, 200L, 4L);
        assertThat(SaturationCriterion.auxiliaryToConfirm(List.of(low, fourPercent))).as("sous le plancher de 5 %").isFalse();
        assertThat(SaturationCriterion.auxiliaryToConfirm(List.of(low, tenPercent))).isTrue();
        assertThat(SaturationCriterion.auxiliaryToConfirm(List.of(tenPercent, tenPercent))).as("part stable").isFalse();
        SaturationWindow none = new SaturationWindow(16, 80, 5000, false, 0, 0, 0, 0, null, null);
        assertThat(SaturationCriterion.auxiliaryToConfirm(List.of(low, none))).isNull();
    }

    @Test
    void sameInputs_sameResult() {
        Run run = new Run(60, 30);
        assertThat(run.analyze()).isEqualTo(run.analyze());
    }
}

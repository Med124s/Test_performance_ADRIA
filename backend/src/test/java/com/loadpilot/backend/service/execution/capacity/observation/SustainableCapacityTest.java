package com.loadpilot.backend.service.execution.capacity.observation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.loadpilot.backend.service.execution.capacity.observation.SustainableCapacity.BoundUnit;
import com.loadpilot.backend.service.execution.capacity.observation.SustainableCapacity.Criterion;
import com.loadpilot.backend.service.execution.capacity.observation.SustainableCapacity.Kind;
import com.loadpilot.backend.service.execution.capacity.observation.TechnicalErrorCriterion.Status;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Capacite maximale soutenable observee (CAP-OBS, CAP-2) : latence severe et refus, saturation, synthese des fenetres. */
class SustainableCapacityTest {

    private static final long REF_P95 = 316;

    /** Fenetres 8 a last, statuts d'erreurs et d'injection, modifiables avant l'analyse. */
    private static final class Run {
        final Map<Integer, CapacityWindow> windows = new HashMap<>();
        final Map<Integer, Status> degradation = new HashMap<>();
        final Map<Integer, Status> failure = new HashMap<>();
        final Map<Integer, SaturationCriterion.Status> saturation = new HashMap<>();
        final Map<Integer, InjectionFidelity.Status> injection = new HashMap<>();
        SustainableCapacity.SaturationSeries saturationSeries = SustainableCapacity.SaturationSeries.NONE;
        final int last;

        Run(int last) {
            this.last = last;
            for (int k = 8; k <= last; k++) put(k, (k - 7) * 25L, 0, 0, 300L);
        }

        /** Fenetre saine par defaut : erreurs et saturation F, injection normale. */
        Run put(int k, long launched, long auxiliary, long refusals, Long p95) {
            windows.put(k, new CapacityWindow(k, k * 5L, 5000, false, launched, auxiliary, launched / 5.0, launched, refusals, p95, launched));
            degradation.put(k, Status.F);
            failure.put(k, Status.F);
            saturation.put(k, SaturationCriterion.Status.F);
            injection.put(k, InjectionFidelity.Status.NORMAL);
            return this;
        }

        /** Toutes les operations de la fenetre k refusees. */
        Run refusalsAt(int k) {
            CapacityWindow w = windows.get(k);
            windows.put(k, new CapacityWindow(k, w.startSecond(), w.durationMs(), false, w.launched(), 0, w.offeredRpsMean(), w.operations(),
                    w.operations(), w.latencyP95Ms(), w.latencySamples()));
            return this;
        }

        SustainableCapacity.Result analyze() {
            return SustainableCapacity.analyze(windows, degradation, failure, saturation, saturationSeries, injection, REF_P95, 8, last);
        }
    }

    private static CapacityWindow window(boolean partial, long operations, long refusals, Long p95, long samples) {
        return new CapacityWindow(9, 45, 5000, partial, operations, 0, 10.0, operations, refusals, p95, samples);
    }

    @Test
    void severeLatency_bothV1ThresholdsStrict_andDataMissingCases() {
        assertThat(SustainableCapacity.severeLatency(window(false, 100, 0, 949L, 100), REF_P95)).as("3 x 316 = 948").isEqualTo(Status.V);
        assertThat(SustainableCapacity.severeLatency(window(false, 100, 0, 948L, 100), REF_P95)).isEqualTo(Status.F);
        assertThat(SustainableCapacity.severeLatency(window(false, 100, 0, 250L, 100), 50L)).as("> 3 x 50 mais pas > 50 + 200")
                .isEqualTo(Status.F);
        assertThat(SustainableCapacity.severeLatency(window(false, 100, 0, 251L, 100), 50L)).isEqualTo(Status.V);
        assertThat(SustainableCapacity.severeLatency(window(false, 100, 0, 5000L, 19), REF_P95)).as("moins de 20 reponses").isEqualTo(Status.DM);
        assertThat(SustainableCapacity.severeLatency(window(false, 100, 0, null, 0), REF_P95)).isEqualTo(Status.DM);
        assertThat(SustainableCapacity.severeLatency(window(false, 100, 0, 5000L, 100), null)).as("sans reference").isEqualTo(Status.DM);
        assertThat(SustainableCapacity.severeLatency(window(true, 100, 0, 5000L, 100), REF_P95)).isEqualTo(Status.DM);
        assertThat(SustainableCapacity.severeLatency(null, REF_P95)).isEqualTo(Status.ABSENT);
    }

    @Test
    void refusals_atLeastFivePercent_inIntegers() {
        assertThat(SustainableCapacity.refusals(window(false, 100, 5, 300L, 100))).isEqualTo(Status.V);
        assertThat(SustainableCapacity.refusals(window(false, 100, 4, 300L, 100))).isEqualTo(Status.F);
        assertThat(SustainableCapacity.refusals(window(false, 19, 19, 300L, 19))).as("moins de 20 operations").isEqualTo(Status.DM);
        assertThat(SustainableCapacity.refusals(window(true, 100, 50, 300L, 100))).isEqualTo(Status.DM);
        assertThat(SustainableCapacity.refusals(null)).isEqualTo(Status.ABSENT);
    }

    @Test
    void demo3Shape_refusalsFromWindow24_capacityIsWindow23_boundsInOperations() {
        Run run = new Run(26);
        run.put(23, 397, 0, 0, 300L);
        run.put(24, 424, 0, 40, 300L);
        run.put(25, 450, 0, 60, 300L);
        run.put(26, 475, 0, 80, 300L);
        run.degradation.put(25, Status.V);
        run.degradation.put(26, Status.V);

        SustainableCapacity.Result r = run.analyze();
        assertThat(r.kind()).isEqualTo(Kind.SUSTAINABLE_CAPACITY);
        assertThat(r.window()).isEqualTo(23);
        assertThat(r.capacity()).isCloseTo(79.4, within(1e-9));
        assertThat(r.onsetWindow()).isEqualTo(24);
        assertThat(r.onsetCriteria()).containsExactly(Criterion.REFUSALS);
        assertThat(r.onsetLimitedByLoadPilot()).isFalse();
        assertThat(r.boundUnit()).isEqualTo(BoundUnit.OPERATIONS);
        assertThat(r.lowerBound()).isCloseTo(79.4, within(1e-9));
        assertThat(r.upperBound()).isCloseTo(84.8, within(1e-9));
        assertThat(r.truncated()).as("serie d'erreurs inachevee, mais un point est confirme").isFalse();
        assertThat(r.criteria().get(0).unfinishedTrueWindows()).isEqualTo(2);
    }

    @Test
    void demo4Shape_onsetLimitedByLoadPilot_excludedWindows_boundsInAttempts() {
        Run run = new Run(21);
        run.put(17, 243, 2, 0, 300L);
        run.put(18, 241, 32, 0, 400L);
        run.put(19, 223, 78, 0, 2000L);
        run.put(20, 325, 0, 0, 2500L);
        run.put(21, 350, 0, 0, 3000L);
        run.injection.put(18, InjectionFidelity.Status.LIMITED_BY_LOADPILOT);
        run.injection.put(19, InjectionFidelity.Status.LIMITED_BY_LOADPILOT);

        SustainableCapacity.Result r = run.analyze();
        assertThat(r.kind()).isEqualTo(Kind.SUSTAINABLE_CAPACITY);
        assertThat(r.window()).as("18 ecartee par P4-QI").isEqualTo(17);
        assertThat(r.capacity()).isCloseTo(48.6, within(1e-9));
        assertThat(r.onsetWindow()).isEqualTo(19);
        assertThat(r.onsetCriteria()).containsExactly(Criterion.SEVERE_LATENCY);
        assertThat(r.onsetLimitedByLoadPilot()).isTrue();
        assertThat(r.boundUnit()).isEqualTo(BoundUnit.ATTEMPTS);
        assertThat(r.lowerBound()).isCloseTo(49.0, within(1e-9));
        assertThat(r.upperBound()).isCloseTo(60.2, within(1e-9));
        assertThat(r.excludedByInjection()).containsExactly(18, 19);
        assertThat(r.stableWindows()).containsExactly(8, 9, 10, 11, 12, 13, 14, 15, 16, 17);
        assertThat(r.criteria().get(2).confirmedWindow()).isEqualTo(21);
    }

    @Test
    void demo5Shape_errorsFromWindow14_bothErrorCriteriaAtOnset() {
        Run run = new Run(16);
        run.put(13, 289, 0, 0, 300L);
        run.put(14, 338, 0, 0, 300L);
        for (int k = 14; k <= 16; k++) {
            run.degradation.put(k, Status.V);
            run.failure.put(k, Status.V);
        }
        SustainableCapacity.Result r = run.analyze();
        assertThat(r.window()).isEqualTo(13);
        assertThat(r.capacity()).isCloseTo(57.8, within(1e-9));
        assertThat(r.upperBound()).isCloseTo(67.6, within(1e-9));
        assertThat(r.onsetCriteria()).containsExactly(Criterion.ERRORS_DEGRADATION, Criterion.ERRORS_FAILURE);

        for (int k = 16; k <= 18; k++) run.saturation.put(k, SaturationCriterion.Status.V);
        run.saturationSeries = new SustainableCapacity.SaturationSeries(true, 14, false, 18, 0);
        SustainableCapacity.Result withSaturation = run.analyze();
        assertThat(withSaturation.window()).as("genou de la saturation au meme debut : valeur inchangee").isEqualTo(13);
        assertThat(withSaturation.capacity()).isCloseTo(57.8, within(1e-9));
        assertThat(withSaturation.onsetCriteria()).containsExactly(Criterion.ERRORS_DEGRADATION, Criterion.ERRORS_FAILURE, Criterion.SATURATION);
    }

    @Test
    void saturationKnee_isTheOnset_beforeItsFirstTrueWindow_andTheKneeIsNotUsedForStability() {
        Run run = new Run(20);
        for (int k = 16; k <= 18; k++) run.saturation.put(k, SaturationCriterion.Status.V);
        run.saturationSeries = new SustainableCapacity.SaturationSeries(true, 15, false, 18, 0);
        for (int k = 18; k <= 20; k++) run.refusalsAt(k);

        SustainableCapacity.Result r = run.analyze();
        assertThat(r.onsetWindow()).isEqualTo(15);
        assertThat(r.onsetCriteria()).containsExactly(Criterion.SATURATION);
        assertThat(r.window()).isEqualTo(14);
        assertThat(r.stableWindows()).as("15 reste stable : le genou ne juge pas la stabilite").contains(15).doesNotContain(16, 17);
        assertThat(r.upperBound()).isCloseTo(40.0, within(1e-9));
        SustainableCapacity.CriterionSeries saturation = r.criteria().get(4);
        assertThat(saturation.criterion()).isEqualTo(Criterion.SATURATION);
        assertThat(saturation.confirmedWindow()).isEqualTo(18);
        assertThat(saturation.onsetFromFirstTrueWindow()).isFalse();
        assertThat(r.windows().get(8).saturation()).isEqualTo(SaturationCriterion.Status.V);
    }

    @Test
    void saturationNotApplicable_doesNotBlockStability_butDataMissingDoes() {
        Run run = new Run(12);
        for (int k = 8; k <= 12; k++) run.saturation.put(k, SaturationCriterion.Status.NA);
        assertThat(run.analyze().window()).as("NA seul non bloquant").isEqualTo(12);
        assertThat(run.analyze().kind()).isEqualTo(Kind.LOWER_BOUND);

        run.saturation.put(12, SaturationCriterion.Status.DM);
        assertThat(run.analyze().window()).isEqualTo(11);
        assertThat(run.analyze().stableWindows()).doesNotContain(12);
    }

    @Test
    void saturationInConfirmation_withoutOtherPoint_isNotConcluded() {
        Run run = new Run(12);
        run.saturation.put(11, SaturationCriterion.Status.V);
        run.saturation.put(12, SaturationCriterion.Status.V);
        run.saturationSeries = new SustainableCapacity.SaturationSeries(false, null, false, null, 2);

        SustainableCapacity.Result r = run.analyze();
        assertThat(r.kind()).isEqualTo(Kind.NOT_CONCLUDED);
        assertThat(r.truncated()).isTrue();
        assertThat(r.window()).isEqualTo(10);
        assertThat(r.criteria().get(4).unfinishedTrueWindows()).isEqualTo(2);
    }

    @Test
    void saturationSeries_onsetIsTheKnee_orTheFirstTrueWindowWithoutKnee() {
        TechnicalErrorCriterion.Series confirmed = new TechnicalErrorCriterion.Series(true, 16, 18, 0);
        SaturationCriterion.Knee knee = new SaturationCriterion.Knee(13, 14, 1.0, 0.0, 60.0, 18, 11);
        SustainableCapacity.SaturationSeries withKnee = SustainableCapacity.SaturationSeries.of(
                new SaturationCriterion.Result(SaturationCriterion.Kind.CONFIRMED, confirmed, knee, List.of(), 3));
        assertThat(withKnee).isEqualTo(new SustainableCapacity.SaturationSeries(true, 14, false, 18, 0));

        SustainableCapacity.SaturationSeries fallback = SustainableCapacity.SaturationSeries.of(
                new SaturationCriterion.Result(SaturationCriterion.Kind.CONFIRMED, confirmed, null, List.of(), 3));
        assertThat(fallback).as("genou non calculable : premiere fenetre vraie").isEqualTo(
                new SustainableCapacity.SaturationSeries(true, 16, true, 18, 0));

        SustainableCapacity.SaturationSeries inProgress = SustainableCapacity.SaturationSeries.of(new SaturationCriterion.Result(
                SaturationCriterion.Kind.IN_CONFIRMATION, new TechnicalErrorCriterion.Series(false, null, null, 1), knee, List.of(), 1));
        assertThat(inProgress).isEqualTo(new SustainableCapacity.SaturationSeries(false, null, false, null, 1));

        Run run = new Run(20);
        for (int k = 16; k <= 18; k++) run.saturation.put(k, SaturationCriterion.Status.V);
        run.saturationSeries = fallback;
        SustainableCapacity.Result r = run.analyze();
        assertThat(r.onsetWindow()).isEqualTo(16);
        assertThat(r.window()).isEqualTo(15);
        assertThat(r.criteria().get(4).onsetFromFirstTrueWindow()).isTrue();
    }

    @Test
    void earliestConfirmedOnsetWins_evenIfConfirmedLater() {
        Run run = new Run(20);
        run.put(16, 225, 0, 0, 2000L);
        run.put(17, 250, 0, 0, 2000L);
        run.put(18, 275, 0, 0, 2000L);
        for (int k = 14; k <= 20; k += 2) run.degradation.put(k, Status.V);
        for (int k = 15; k <= 19; k += 2) run.degradation.put(k, Status.DM);

        SustainableCapacity.Result r = run.analyze();
        assertThat(r.criteria().get(0).onsetWindow()).as("V DM V DM V : confirme en 18").isEqualTo(14);
        assertThat(r.criteria().get(0).confirmedWindow()).isEqualTo(18);
        assertThat(r.criteria().get(2).onsetWindow()).isEqualTo(16);
        assertThat(r.onsetWindow()).isEqualTo(14);
        assertThat(r.window()).isEqualTo(13);
        assertThat(r.onsetCriteria()).containsExactly(Criterion.ERRORS_DEGRADATION);
    }

    @Test
    void withoutConfirmedPoint_lowerBoundIsTheLastStableWindow_dataMissingIsNotStable() {
        Run run = new Run(13);
        run.put(13, 200, 0, 0, null);
        run.windows.put(12, new CapacityWindow(12, 60, 5000, false, 150, 0, 30.0, 150, 0, 300L, 10));
        run.put(11, 100, 0, 0, 300L);
        run.put(10, 120, 0, 0, 300L);

        SustainableCapacity.Result r = run.analyze();
        assertThat(r.kind()).isEqualTo(Kind.LOWER_BOUND);
        assertThat(r.window()).as("12 et 13 : latence non jugee ; 11 est la derniere stable, meme sous 10").isEqualTo(11);
        assertThat(r.capacity()).isCloseTo(20.0, within(1e-9));
        assertThat(r.onsetWindow()).isNull();
        assertThat(r.lowerBound()).isNull();
        assertThat(r.boundUnit()).isNull();
        assertThat(r.truncated()).isFalse();
    }

    @Test
    void unfinishedSeriesAtTheEnd_isTruncated_andAnAbsentWindowBreaksTheSeries() {
        Run run = new Run(12);
        run.windows.remove(10);
        run.refusalsAt(9).refusalsAt(11).refusalsAt(12);
        SustainableCapacity.Result r = run.analyze();
        assertThat(r.kind()).as("jamais \"au moins\" avec une serie en cours").isEqualTo(Kind.NOT_CONCLUDED);
        assertThat(r.truncated()).isTrue();
        assertThat(r.criteria().get(3).confirmed()).as("fenetre 10 absente : la serie repart").isFalse();
        assertThat(r.criteria().get(3).unfinishedTrueWindows()).isEqualTo(2);
        assertThat(r.windows().get(2).severeLatency()).isEqualTo(Status.ABSENT);
        assertThat(r.window()).isEqualTo(8);
    }

    @Test
    void onsetAtTheFirstJudgedWindow_isUndetermined() {
        Run run = new Run(10);
        run.refusalsAt(8).refusalsAt(9).refusalsAt(10);
        SustainableCapacity.Result r = run.analyze();
        assertThat(r.kind()).isEqualTo(Kind.UNDETERMINED);
        assertThat(r.capacity()).isNull();
        assertThat(r.onsetWindow()).isEqualTo(8);
        assertThat(r.stableWindows()).isEmpty();
    }

    @Test
    void sameInputs_sameResult() {
        Run run = new Run(20);
        assertThat(run.analyze()).isEqualTo(run.analyze());
    }
}

package com.loadpilot.backend.service.execution.capacity.observation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.loadpilot.backend.service.execution.capacity.observation.TechnicalErrorCriterion.NotJudged;
import com.loadpilot.backend.service.execution.capacity.observation.TechnicalErrorCriterion.Reference;
import com.loadpilot.backend.service.execution.capacity.observation.TechnicalErrorCriterion.Series;
import com.loadpilot.backend.service.execution.capacity.observation.TechnicalErrorCriterion.Status;
import com.loadpilot.backend.service.execution.capacity.observation.TechnicalErrorCriterion.WindowVerdict;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/** Critere d'erreurs techniques observe (P3-ERR) : verdicts d'une fenetre et series G = 2 (POINT_DE_RUPTURE_V2.md, P3.6). */
class TechnicalErrorCriterionTest {

    private static final Reference CLEAN_REFERENCE = new Reference(0, 60);

    private static ErrorWindow window(int index, long operations, long errors) {
        return new ErrorWindow(index, index * 5L, false, operations, errors, operations, operations - errors, 0, 1, 10.0);
    }

    /** Suite de la conception : V vraie, N non jugee, F fausse, A absente de l'historique ; fenetres numerotees a partir de 1. */
    private static Series run(String sequence) {
        TechnicalErrorCriterion.SeriesTracker tracker = new TechnicalErrorCriterion.SeriesTracker();
        for (int i = 0; i < sequence.length(); i++) {
            tracker.accept(i + 1, switch (sequence.charAt(i)) {
                case 'V' -> Status.V;
                case 'F' -> Status.F;
                case 'N' -> Status.DM;
                case 'A' -> Status.ABSENT;
                default -> throw new IllegalArgumentException(sequence);
            });
        }
        return tracker.series();
    }

    private static void assertConfirmed(String sequence, int confirmed, int onset) {
        assertThat(run(sequence)).as(sequence).isEqualTo(new Series(true, onset, confirmed, 0));
    }

    private static void assertUnconfirmed(String sequence, int unfinishedTrue) {
        assertThat(run(sequence)).as(sequence).isEqualTo(new Series(false, null, null, unfinishedTrue));
    }

    @Test
    void seriesRule_G1toG14_fromTheDesignDocument() {
        assertConfirmed("VVV", 3, 1);                 // G1
        assertConfirmed("VNVNV", 5, 1);               // G2
        assertConfirmed("VNNVNNV", 7, 1);             // G3 : etendue maximale
        assertConfirmed("VNNNVVV", 7, 5);             // G4 : continuite rompue en 4
        assertUnconfirmed("VVNNNVV", 2);              // G5
        assertUnconfirmed("VNNVNNNVV", 2);            // G6
        assertConfirmed("NNNVVV", 6, 4);              // G7
        assertConfirmed("VNFVVV", 6, 4);              // G8 : fausse = rupture
        assertConfirmed("VVAVVV", 6, 4);              // G9 : absente = remise a zero
        assertConfirmed("VNNVV", 5, 1);               // G10 : NA et DM comptent pareil
        assertUnconfirmed("VVNN", 2);                 // G11
        assertUnconfirmed("VVNNN", 0);                // G12
        assertUnconfirmed("VFVFVF", 0);               // G13
        assertUnconfirmed("VNNVNN", 2);               // G14 : G3 tronque a 6
    }

    @Test
    void onlyTheFirstConfirmedPointIsKept() {
        assertConfirmed("VVVFVVV", 3, 1);
    }

    @Test
    void a1_isComparedInIntegers_exactlyOnePointIsEnough() {
        // p = (E + 1) / (N + 2) = 2/100, fenetre 3/100 : exactement 1 point ; en double, l'ecart vaut un peu moins de 0,01.
        assertThat(3 / 100.0 - 2 / 100.0).isLessThan(0.01);
        assertThat(TechnicalErrorCriterion.a1(3, 100, 1, 98)).isTrue();
        assertThat(TechnicalErrorCriterion.a1(3, 101, 1, 98)).isFalse();
    }

    @Test
    void a3_usesTheNullHypothesisVariance_valuesComputedIndependently() {
        // Valeurs calculees hors Java (Python) : Delta = 4,40632..., z = Delta / racine(V) = 5,84311...
        WindowVerdict v = TechnicalErrorCriterion.judge(CLEAN_REFERENCE, window(10, 25, 10));
        assertThat(v.delta()).isCloseTo(4.406325778835018, within(1e-12));
        assertThat(v.zScore()).isCloseTo(5.843119211298341, within(1e-12));
        assertThat(v.a3()).isTrue();
        // 1,8 % d'erreurs sur 300 operations contre 0/60 : z = 0,69, loin du seuil 4,19.
        WindowVerdict low = TechnicalErrorCriterion.judge(CLEAN_REFERENCE, window(10, 300, 5));
        assertThat(low.zScore()).isCloseTo(0.6928597217733694, within(1e-12));
        assertThat(low.a3()).isFalse();
    }

    @Test
    void failureLikeR4_isTrueForBothCriteria() {
        WindowVerdict v = TechnicalErrorCriterion.judge(CLEAN_REFERENCE, window(10, 25, 10));
        assertThat(v.a1()).isTrue();
        assertThat(v.a2()).isTrue();
        assertThat(v.degradation()).isEqualTo(Status.V);
        assertThat(v.failure()).isEqualTo(Status.V);
        assertThat(v.notJudged()).isNull();
    }

    @Test
    void degradationWithoutFailure_belowFivePercent() {
        WindowVerdict v = TechnicalErrorCriterion.judge(new Reference(0, 10_000), window(10, 1000, 40));
        assertThat(v.degradation()).isEqualTo(Status.V);
        assertThat(v.failure()).as("4 % < 5 %").isEqualTo(Status.F);
    }

    @Test
    void cleanWindow_isFalse_andAWindowWithoutErrorsIsNeverTrue() {
        WindowVerdict clean = TechnicalErrorCriterion.judge(CLEAN_REFERENCE, window(8, 25, 0));
        assertThat(clean.degradation()).isEqualTo(Status.F);
        assertThat(clean.failure()).isEqualTo(Status.F);
        assertThat(clean.a1()).isFalse();
        // Cas de la conception ou A3 seul pouvait etre vrai sans erreur (variance de Wald) : jamais une degradation.
        WindowVerdict none = TechnicalErrorCriterion.judge(new Reference(0, 1_000_000), window(8, 20, 0));
        assertThat(none.degradation()).isEqualTo(Status.F);
        assertThat(none.failure()).isEqualTo(Status.F);
    }

    @Test
    void windowsWithMissingData_areNotJudged() {
        ErrorWindow partial = new ErrorWindow(8, 40, true, 25, 10, 25, 15, 0, 1, 10.0);
        ErrorWindow replays = new ErrorWindow(8, 40, false, 25, 10, 25, 15, 1, 1, 10.0);
        assertThat(TechnicalErrorCriterion.judge(CLEAN_REFERENCE, partial).notJudged()).isEqualTo(NotJudged.PARTIAL_WINDOW);
        assertThat(TechnicalErrorCriterion.judge(CLEAN_REFERENCE, replays).notJudged()).isEqualTo(NotJudged.THROTTLE_REPLAYS);
        WindowVerdict small = TechnicalErrorCriterion.judge(CLEAN_REFERENCE, window(8, 19, 19));
        assertThat(small.notJudged()).isEqualTo(NotJudged.TOO_FEW_OPERATIONS);
        assertThat(small.degradation()).isEqualTo(Status.DM);
        assertThat(small.failure()).isEqualTo(Status.DM);
        assertThat(small.a3()).isNull();
    }

    @Test
    void analyze_judgesFromWindow8_absentWindowsResetTheSeries_andCountsJudgedWindows() {
        Map<Integer, ErrorWindow> windows = new TreeMap<>();
        windows.put(8, window(8, 25, 0));
        windows.put(9, window(9, 25, 10));
        windows.put(10, window(10, 25, 10));
        // 11 absente de l'historique
        windows.put(12, window(12, 25, 10));
        windows.put(13, window(13, 10, 5));      // non jugee (moins de 20 operations)
        windows.put(14, window(14, 25, 10));
        windows.put(15, window(15, 25, 10));
        TechnicalErrorCriterion.Result r = TechnicalErrorCriterion.analyze(CLEAN_REFERENCE, windows, 8, 15);
        assertThat(r.windows()).extracting(WindowVerdict::degradation)
                .containsExactly(Status.F, Status.V, Status.V, Status.ABSENT, Status.V, Status.DM, Status.V, Status.V);
        assertThat(r.degradation()).isEqualTo(new Series(true, 12, 15, 0));
        assertThat(r.failure()).isEqualTo(new Series(true, 12, 15, 0));
        assertThat(r.judgedWindows()).isEqualTo(6);
    }
}

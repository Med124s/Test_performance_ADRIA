package com.loadpilot.backend.service.execution.capacity.observation;

import static com.loadpilot.backend.service.execution.capacity.observation.ErrorCriterionSettings.A2_THRESHOLD;
import static com.loadpilot.backend.service.execution.capacity.observation.ErrorCriterionSettings.CONFIRMATION_WINDOWS;
import static com.loadpilot.backend.service.execution.capacity.observation.ErrorCriterionSettings.EQUALITY_TOLERANCE;
import static com.loadpilot.backend.service.execution.capacity.observation.ErrorCriterionSettings.FAILURE_DIVISOR;
import static com.loadpilot.backend.service.execution.capacity.observation.ErrorCriterionSettings.KAPPA;
import static com.loadpilot.backend.service.execution.capacity.observation.ErrorCriterionSettings.MAX_GAP;
import static com.loadpilot.backend.service.execution.capacity.observation.ErrorCriterionSettings.MIN_OPERATIONS;
import static com.loadpilot.backend.service.execution.capacity.observation.ErrorCriterionSettings.MIN_RISE_POINTS;
import static com.loadpilot.backend.service.execution.capacity.observation.ErrorCriterionSettings.TAU;
import static com.loadpilot.backend.service.execution.capacity.observation.ErrorCriterionSettings.Z_STAR;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Critere d'erreurs techniques du mode stress V2, en observation (P3-ERR) : fonction pure, deterministe, sans horloge,
 * sans base et sans etat partage. Elle juge chaque fenetre contre la reference de depart, puis cherche les series de
 * 3 fenetres vraies (regle G = 2) pour la degradation et la defaillance (POINT_DE_RUPTURE_V2.md, P3.6, formalisation du
 * 28/12/2026). Reference non enrichie : seules les fenetres 2 a 7 y entrent.
 */
public final class TechnicalErrorCriterion {

    /** Statut d'une fenetre pour un critere : vraie, fausse, donnees manquantes, ou absente de l'historique. */
    public enum Status { V, F, DM, ABSENT }

    /** Raison d'une fenetre non jugee (DM). */
    public enum NotJudged { PARTIAL_WINDOW, TOO_FEW_OPERATIONS, THROTTLE_REPLAYS }

    /** Reference de depart : erreurs techniques E et operations N cumulees sur les fenetres 2 a 7. */
    public record Reference(long errors, long operations) {

        /** Taux lisse p = (E + 1) / (N + 2), toujours dans ]0, 1[. */
        public double smoothedRate() {
            return (errors + 1) / (double) (operations + 2);
        }
    }

    /**
     * Verdicts d'une fenetre. a1, a2, a3, binomialTail, delta et zScore sont null quand la fenetre n'est pas jugee ;
     * zScore = Delta / racine de V (A3 vrai si zScore depasse z*).
     */
    public record WindowVerdict(int index, Status degradation, Status failure, NotJudged notJudged, Boolean a1, Boolean a2,
            Boolean a3, Double binomialTail, Double delta, Double zScore) {
    }

    /** Serie d'un critere : confirmee (debut et confirmation), ou nombre de fenetres vraies d'une serie inachevee. */
    public record Series(boolean confirmed, Integer onsetWindow, Integer confirmedWindow, int unfinishedTrueWindows) {
    }

    public record Result(List<WindowVerdict> windows, Series degradation, Series failure, int judgedWindows) {
    }

    private TechnicalErrorCriterion() {
    }

    /**
     * Analyse des fenetres FIRST_JUDGED_WINDOW a lastIndex ; un index absent de la table est une fenetre absente de
     * l'historique (remise a zero des series).
     */
    public static Result analyze(Reference reference, Map<Integer, ErrorWindow> windowsByIndex, int firstIndex, int lastIndex) {
        List<WindowVerdict> verdicts = new ArrayList<>();
        SeriesTracker degradation = new SeriesTracker();
        SeriesTracker failure = new SeriesTracker();
        int judged = 0;
        for (int k = firstIndex; k <= lastIndex; k++) {
            ErrorWindow w = windowsByIndex.get(k);
            WindowVerdict v = w == null
                    ? new WindowVerdict(k, Status.ABSENT, Status.ABSENT, null, null, null, null, null, null, null)
                    : judge(reference, w);
            if (v.degradation() == Status.V || v.degradation() == Status.F) judged++;
            degradation.accept(k, v.degradation());
            failure.accept(k, v.failure());
            verdicts.add(v);
        }
        return new Result(verdicts, degradation.series(), failure.series(), judged);
    }

    /** Verdicts d'une fenetre presente de l'historique. */
    static WindowVerdict judge(Reference reference, ErrorWindow w) {
        NotJudged notJudged = w.partial() ? NotJudged.PARTIAL_WINDOW
                : w.throttleReplays() > 0 ? NotJudged.THROTTLE_REPLAYS
                : w.operations() < MIN_OPERATIONS ? NotJudged.TOO_FEW_OPERATIONS
                : null;
        if (notJudged != null) {
            return new WindowVerdict(w.index(), Status.DM, Status.DM, notJudged, null, null, null, null, null, null);
        }
        long e = w.technicalErrors();
        long n = w.operations();
        long bigE = reference.errors();
        long bigN = reference.operations();
        boolean a1 = a1(e, n, bigE, bigN);
        double tail = StatMath.binomialUpperTail(e, n, bigE + 1, bigN + 2);
        boolean a2 = StatMath.binomialUpperTailAtMost(e, n, bigE + 1, bigN + 2, A2_THRESHOLD);
        double delta = delta(e, n, bigE, bigN);
        double sd = StrictMath.sqrt(variance(e, n, bigE, bigN));
        boolean a3 = delta - Z_STAR * sd >= EQUALITY_TOLERANCE * StrictMath.max(1.0, StrictMath.abs(delta));
        boolean degradation = a1 && a2 && a3;
        boolean failure = Math.multiplyExact((long) FAILURE_DIVISOR, e) >= n && a2 && a3;
        return new WindowVerdict(w.index(), degradation ? Status.V : Status.F, failure ? Status.V : Status.F, null, a1, a2, a3,
                tail, delta, delta / sd);
    }

    /**
     * A1, hausse d'au moins MIN_RISE_POINTS point(s) en forme entiere :
     * e/n - (E + 1)/(N + 2) >= points/100 <=> 100 (e (N + 2) - n (E + 1)) >= points n (N + 2).
     */
    static boolean a1(long e, long n, long bigE, long bigN) {
        long b = Math.addExact(bigN, 2);
        long a = Math.addExact(bigE, 1);
        long gap = Math.subtractExact(Math.multiplyExact(e, b), Math.multiplyExact(n, a));
        return Math.multiplyExact(100L, gap) >= Math.multiplyExact(Math.multiplyExact((long) MIN_RISE_POINTS, n), b);
    }

    /** Delta = logit de la fenetre - logit de la reference, corriges de 1/2. */
    static double delta(long e, long n, long bigE, long bigN) {
        double window = StrictMath.log((e + 0.5) / (n - e + 0.5));
        double ref = StrictMath.log((bigE + 0.5) / (bigN - bigE + 0.5));
        return window - ref;
    }

    /** Variance sous l'hypothese nulle : (1/n + 1/N) / (q (1 - q)) + kappa tau^2, q = (E + e + 1/2) / (N + n + 1). */
    static double variance(long e, long n, long bigE, long bigN) {
        double q = (bigE + e + 0.5) / (bigN + n + 1.0);
        return (1.0 / n + 1.0 / bigN) / (q * (1 - q)) + KAPPA * TAU * TAU;
    }

    /**
     * Automate des series (G = 2) : c fenetres vraies dans la serie en cours, g fenetres non jugees consecutives depuis la
     * derniere vraie, d son debut. Une fenetre fausse ou absente rompt la serie ; la troisieme non jugee consecutive aussi.
     * Seul le premier point confirme est garde.
     */
    static final class SeriesTracker {
        private int c;
        private int g;
        private int d;
        private Integer onset;
        private Integer confirmed;

        void accept(int k, Status status) {
            if (confirmed != null) return;
            switch (status) {
                case V -> {
                    if (c == 0) d = k;
                    c++;
                    g = 0;
                    if (c == CONFIRMATION_WINDOWS) {
                        onset = d;
                        confirmed = k;
                    }
                }
                case F, ABSENT -> {
                    c = 0;
                    g = 0;
                }
                case DM -> {
                    if (c >= 1 && ++g > MAX_GAP) {
                        c = 0;
                        g = 0;
                    }
                }
            }
        }

        Series series() {
            return confirmed != null ? new Series(true, onset, confirmed, 0) : new Series(false, null, null, c);
        }
    }
}

package com.loadpilot.backend.service.execution.capacity.observation;

import static com.loadpilot.backend.service.execution.capacity.observation.SaturationSettings.AUXILIARY_SHARE_FLOOR;
import static com.loadpilot.backend.service.execution.capacity.observation.SaturationSettings.AUXILIARY_VARIATION_RATIO;
import static com.loadpilot.backend.service.execution.capacity.observation.SaturationSettings.BLOCK_WINDOWS;
import static com.loadpilot.backend.service.execution.capacity.observation.SaturationSettings.FIRST_JUDGED_WINDOW;
import static com.loadpilot.backend.service.execution.capacity.observation.SaturationSettings.FIRST_RAMP_WINDOW;
import static com.loadpilot.backend.service.execution.capacity.observation.SaturationSettings.MAX_EFFICIENCY;
import static com.loadpilot.backend.service.execution.capacity.observation.SaturationSettings.MAX_SLOPE;
import static com.loadpilot.backend.service.execution.capacity.observation.SaturationSettings.MIN_LOAD_VARIATION_RPS;
import static com.loadpilot.backend.service.execution.capacity.observation.SaturationSettings.MIN_RESULTS;
import static com.loadpilot.backend.service.execution.capacity.observation.SaturationSettings.MIN_SEGMENT_POINTS;
import static com.loadpilot.backend.service.execution.capacity.observation.SaturationSettings.QUEUE_STD_ERRORS;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Critere de saturation du mode stress V2, en observation (SAT-OBS) : fonction pure et deterministe. Le debit traite
 * (reponses sans erreur technique) cesse de suivre la charge presentee alignee (POINT_DE_RUPTURE_V2.md, 4.2, P3.6 et F1) :
 * regression sur le bloc [k - 5, k], verdict vrai si pente < 0,5 et efficacite de k < 0,9 ; series G = 2 ; genou par
 * ajustement en deux segments continus, plateau = mediane du traite entre le genou et la confirmation.
 */
public final class SaturationCriterion {

    /** V, F ; NA (non applicable) et DM (donnees manquantes) : non jugees, de meme poids pour les series ; ABSENT. */
    public enum Status { V, F, NA, DM, ABSENT }

    /** Raison d'une fenetre non jugee, dans l'ordre d'evaluation de P3.6 (NA structurel, DM, puis NA lie a la charge). */
    public enum Reason { BEFORE_FIRST_BLOCK, BLOCK_DATA_MISSING, LIMITED_BY_LOADPILOT, LOAD_VARIATION_TOO_SMALL }

    /** CONFIRMED : serie de 3 ; IN_CONFIRMATION : serie en cours a la fin de l'historique ; NOT_OBSERVED : aucune. */
    public enum Kind { CONFIRMED, IN_CONFIRMATION, NOT_OBSERVED }

    /**
     * Une fenetre. alignedPresentedRps, treatedRps et efficiency sont donnes pour toute fenetre presente ; slope,
     * slopeStdError et loadVariationRps quand le bloc est complet. Indices, jamais des verdicts : occupancySlope, pente par
     * fenetre de "en vol / charge presentee alignee" (temps passe dans le systeme, loi de Little : les requetes en vol
     * montent d'elles-memes avec la charge), queueGrowing si elle depasse 3 erreurs standard ; part des auxiliaires.
     */
    public record WindowResult(int index, Status status, Reason reason, Double alignedPresentedRps, Double treatedRps, Double efficiency,
            Double slope, Double slopeStdError, Double loadVariationRps, Double occupancySlope, Boolean queueGrowing, Double auxiliaryShare,
            Boolean auxiliaryToConfirm) {
    }

    /**
     * Genou : hingeWindow, derniere fenetre du premier segment ; kneeWindow, premiere fenetre apres la rupture de pente
     * (debut de l'anomalie) ; plateau = mediane du traite de kneeWindow a plateauTo.
     */
    public record Knee(int hingeWindow, int kneeWindow, double slopeBefore, double slopeAfter, double plateauTreatedRps, int plateauTo,
            int points) {
    }

    public record Result(Kind kind, TechnicalErrorCriterion.Series series, Knee knee, List<WindowResult> windows, int judgedWindows) {
    }

    private SaturationCriterion() {
    }

    /**
     * Analyse des fenetres FIRST_RAMP_WINDOW a lastIndex. launchedBySecond : operations lancees par seconde de test ;
     * injection : statuts de P4-QI ; une fenetre absente de "windows" est absente de l'historique.
     */
    public static Result analyze(Map<Integer, SaturationWindow> windows, Map<Long, Long> launchedBySecond,
            Map<Integer, InjectionFidelity.Status> injection, int lastIndex) {
        TechnicalErrorCriterion.SeriesTracker tracker = new TechnicalErrorCriterion.SeriesTracker();
        List<WindowResult> rows = new ArrayList<>();
        Integer lastTrue = null;
        int judged = 0;
        for (int k = FIRST_RAMP_WINDOW; k <= lastIndex; k++) {
            WindowResult r = judge(k, windows, launchedBySecond, injection);
            if (r.status() == Status.V) lastTrue = k;
            if (r.status() == Status.V || r.status() == Status.F) judged++;
            tracker.accept(k, switch (r.status()) {
                case V -> TechnicalErrorCriterion.Status.V;
                case F -> TechnicalErrorCriterion.Status.F;
                case NA, DM -> TechnicalErrorCriterion.Status.DM;
                case ABSENT -> TechnicalErrorCriterion.Status.ABSENT;
            });
            rows.add(r);
        }
        TechnicalErrorCriterion.Series series = tracker.series();
        Kind kind = series.confirmed() ? Kind.CONFIRMED : series.unfinishedTrueWindows() > 0 ? Kind.IN_CONFIRMATION : Kind.NOT_OBSERVED;
        Integer upTo = kind == Kind.CONFIRMED ? series.confirmedWindow() : kind == Kind.IN_CONFIRMATION ? lastTrue : null;
        Knee knee = upTo == null ? null : knee(windows, launchedBySecond, injection, upTo);
        return new Result(kind, series, knee, rows, judged);
    }

    static WindowResult judge(int k, Map<Integer, SaturationWindow> windows, Map<Long, Long> launchedBySecond,
            Map<Integer, InjectionFidelity.Status> injection) {
        SaturationWindow w = windows.get(k);
        if (w == null) return new WindowResult(k, Status.ABSENT, null, null, null, null, null, null, null, null, null, null, null);
        Double aligned = alignedPresentedRps(w, launchedBySecond);
        double treated = w.treatedPerSecond();
        Double efficiency = aligned == null || aligned <= 0 ? null : treated / aligned;
        if (k < FIRST_JUDGED_WINDOW) {
            return new WindowResult(k, Status.NA, Reason.BEFORE_FIRST_BLOCK, aligned, treated, efficiency, null, null, null, null, null,
                    w.auxiliaryShare(), null);
        }
        List<SaturationWindow> block = new ArrayList<>();
        for (int j = k - BLOCK_WINDOWS + 1; j <= k; j++) block.add(windows.get(j));
        boolean complete = block.stream().allMatch(b -> b != null && !b.partial());
        Double occupancySlope = null;
        Boolean queueGrowing = null;
        Boolean auxiliaryToConfirm = null;
        if (complete) {
            double[] t = new double[BLOCK_WINDOWS];
            double[] q = new double[BLOCK_WINDOWS];
            boolean measured = true;
            for (int i = 0; i < BLOCK_WINDOWS && measured; i++) {
                SaturationWindow b = block.get(i);
                Double load = alignedPresentedRps(b, launchedBySecond);
                measured = b.inFlightLast() != null && load != null && load > 0;
                if (measured) {
                    t[i] = b.index();
                    q[i] = b.inFlightLast() / load;
                }
            }
            if (measured) {
                double[] fit = ols(t, q);
                occupancySlope = fit[1];
                queueGrowing = fit[1] > QUEUE_STD_ERRORS * fit[2];
            }
            auxiliaryToConfirm = auxiliaryToConfirm(block);
        }

        boolean missing = !complete || block.stream().anyMatch(b -> b.operations() < MIN_RESULTS);
        double[] x = new double[BLOCK_WINDOWS];
        double[] y = new double[BLOCK_WINDOWS];
        if (!missing) {
            for (int i = 0; i < BLOCK_WINDOWS; i++) {
                Double e = alignedPresentedRps(block.get(i), launchedBySecond);
                if (e == null) {
                    missing = true;
                    break;
                }
                x[i] = e;
                y[i] = block.get(i).treatedPerSecond();
            }
        }
        if (missing || efficiency == null) {
            return new WindowResult(k, Status.DM, Reason.BLOCK_DATA_MISSING, aligned, treated, efficiency, null, null, null, occupancySlope,
                    queueGrowing, w.auxiliaryShare(), auxiliaryToConfirm);
        }
        double[] fit = ols(x, y);
        double variation = Arrays.stream(x).max().orElseThrow() - Arrays.stream(x).min().orElseThrow();
        Reason reason = null;
        for (SaturationWindow b : block) {
            if (injection.get(b.index()) == InjectionFidelity.Status.LIMITED_BY_LOADPILOT) reason = Reason.LIMITED_BY_LOADPILOT;
        }
        if (reason == null && variation < MIN_LOAD_VARIATION_RPS) reason = Reason.LOAD_VARIATION_TOO_SMALL;
        Status status = reason != null ? Status.NA : fit[1] < MAX_SLOPE && efficiency < MAX_EFFICIENCY ? Status.V : Status.F;
        return new WindowResult(k, status, reason, aligned, treated, efficiency, fit[1], fit[2], variation, occupancySlope, queueGrowing,
                w.auxiliaryShare(), auxiliaryToConfirm);
    }

    /**
     * Charge presentee alignee (F1) : lancements sur [t0 - L, t1 - L[ divises par la duree, L = temps de reponse moyen de la
     * fenetre, lancements supposes uniformes dans chaque seconde (prorata). null pour une fenetre de duree nulle.
     */
    static Double alignedPresentedRps(SaturationWindow w, Map<Long, Long> launchedBySecond) {
        if (w.durationMs() <= 0) return null;
        double lag = w.avgResponseMs() == null ? 0 : w.avgResponseMs() / 1000.0;
        double from = w.startSecond() - lag;
        double to = w.startSecond() + w.durationMs() / 1000.0 - lag;
        double total = 0;
        for (long s = (long) StrictMath.floor(from); s < to; s++) {
            double overlap = StrictMath.min(to, s + 1) - StrictMath.max(from, s);
            if (overlap > 0) total += launchedBySecond.getOrDefault(s, 0L) * overlap;
        }
        return total / (to - from);
    }

    /** Moindres carres : {ordonnee, pente, erreur standard de la pente} ; erreur standard 0 avec moins de 3 points. */
    static double[] ols(double[] x, double[] y) {
        int n = x.length;
        double mx = 0;
        double my = 0;
        for (int i = 0; i < n; i++) {
            mx += x[i];
            my += y[i];
        }
        mx /= n;
        my /= n;
        double sxx = 0;
        double sxy = 0;
        for (int i = 0; i < n; i++) {
            sxx += (x[i] - mx) * (x[i] - mx);
            sxy += (x[i] - mx) * (y[i] - my);
        }
        if (sxx == 0) return new double[] {my, 0, 0};
        double slope = sxy / sxx;
        double intercept = my - slope * mx;
        double ssr = 0;
        for (int i = 0; i < n; i++) {
            double r = y[i] - intercept - slope * x[i];
            ssr += r * r;
        }
        double se = n > 2 ? StrictMath.sqrt(ssr / (n - 2) / sxx) : 0;
        return new double[] {intercept, slope, se};
    }

    /** Garde-fou des auxiliaires (3.3, regle 5) : part haute > 5 % et variation > 20 % de cette part ; null sans tentative. */
    static Boolean auxiliaryToConfirm(List<SaturationWindow> block) {
        double min = Double.MAX_VALUE;
        double max = -1;
        for (SaturationWindow b : block) {
            Double share = b.auxiliaryShare();
            if (share == null) return null;
            min = StrictMath.min(min, share);
            max = StrictMath.max(max, share);
        }
        return max > AUXILIARY_SHARE_FLOOR && max - min > AUXILIARY_VARIATION_RATIO * max;
    }

    /**
     * Ajustement en deux segments continus T = a + b E + c (E - E_h)+ sur les fenetres utilisables de FIRST_RAMP_WINDOW a
     * upTo (presentes, completes, au moins 20 resultats, non limitees par LoadPilot) ; h minimise la somme des carres
     * (premier minimum), avec au moins MIN_SEGMENT_POINTS points de chaque cote. null si trop peu de points.
     */
    static Knee knee(Map<Integer, SaturationWindow> windows, Map<Long, Long> launchedBySecond, Map<Integer, InjectionFidelity.Status> injection,
            int upTo) {
        List<Integer> index = new ArrayList<>();
        List<Double> e = new ArrayList<>();
        List<Double> t = new ArrayList<>();
        for (int j = FIRST_RAMP_WINDOW; j <= upTo; j++) {
            SaturationWindow w = windows.get(j);
            if (w == null || w.partial() || w.operations() < MIN_RESULTS) continue;
            if (injection.get(j) == InjectionFidelity.Status.LIMITED_BY_LOADPILOT) continue;
            Double aligned = alignedPresentedRps(w, launchedBySecond);
            if (aligned == null) continue;
            index.add(j);
            e.add(aligned);
            t.add(w.treatedPerSecond());
        }
        int n = index.size();
        int best = -1;
        double bestSse = Double.MAX_VALUE;
        double[] bestBeta = null;
        for (int h = MIN_SEGMENT_POINTS; h <= n - 1 - MIN_SEGMENT_POINTS; h++) {
            double eh = e.get(h);
            double[][] rows = new double[n][];
            for (int i = 0; i < n; i++) rows[i] = new double[] {1, e.get(i), StrictMath.max(0, e.get(i) - eh)};
            double[] beta = leastSquares(rows, t);
            if (beta == null) continue;
            double sse = 0;
            for (int i = 0; i < n; i++) {
                double r = t.get(i) - beta[0] - beta[1] * rows[i][1] - beta[2] * rows[i][2];
                sse += r * r;
            }
            if (sse < bestSse) {
                bestSse = sse;
                best = h;
                bestBeta = beta;
            }
        }
        if (best < 0) return null;
        List<Double> plateau = new ArrayList<>(t.subList(best + 1, n));
        plateau.sort(Double::compare);
        int m = plateau.size();
        double median = m % 2 == 1 ? plateau.get(m / 2) : (plateau.get(m / 2 - 1) + plateau.get(m / 2)) / 2;
        return new Knee(index.get(best), index.get(best + 1), bestBeta[1], bestBeta[1] + bestBeta[2], median, index.get(n - 1), n);
    }

    /** Equations normales 3 x 3 resolues par elimination de Gauss avec pivot partiel ; null si le systeme est degenere. */
    private static double[] leastSquares(double[][] rows, List<Double> y) {
        double[][] m = new double[3][4];
        for (int i = 0; i < rows.length; i++) {
            for (int p = 0; p < 3; p++) {
                for (int q = 0; q < 3; q++) m[p][q] += rows[i][p] * rows[i][q];
                m[p][3] += rows[i][p] * y.get(i);
            }
        }
        for (int p = 0; p < 3; p++) {
            int pivot = p;
            for (int r = p + 1; r < 3; r++) if (StrictMath.abs(m[r][p]) > StrictMath.abs(m[pivot][p])) pivot = r;
            double[] swap = m[p];
            m[p] = m[pivot];
            m[pivot] = swap;
            if (StrictMath.abs(m[p][p]) < 1e-9) return null;
            for (int r = 0; r < 3; r++) {
                if (r == p) continue;
                double f = m[r][p] / m[p][p];
                for (int c = p; c < 4; c++) m[r][c] -= f * m[p][c];
            }
        }
        return new double[] {m[0][3] / m[0][0], m[1][3] / m[1][1], m[2][3] / m[2][2]};
    }
}

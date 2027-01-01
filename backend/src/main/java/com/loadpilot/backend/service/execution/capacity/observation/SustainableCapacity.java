package com.loadpilot.backend.service.execution.capacity.observation;

import static com.loadpilot.backend.service.execution.capacity.observation.SustainableCapacitySettings.LATENCY_FACTOR;
import static com.loadpilot.backend.service.execution.capacity.observation.SustainableCapacitySettings.LATENCY_MARGIN_MS;
import static com.loadpilot.backend.service.execution.capacity.observation.SustainableCapacitySettings.MIN_LATENCY_SAMPLES;
import static com.loadpilot.backend.service.execution.capacity.observation.SustainableCapacitySettings.MIN_OPERATIONS;
import static com.loadpilot.backend.service.execution.capacity.observation.SustainableCapacitySettings.REFUSAL_DIVISOR;

import com.loadpilot.backend.service.execution.capacity.observation.TechnicalErrorCriterion.Status;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Capacite maximale soutenable observee (CAP-OBS, version CAP-2) : fonction pure et deterministe, synthese des fenetres
 * deja jugees.
 * Valeur = operations lancees par seconde de la derniere fenetre stable avant le plus precoce des debuts d'anomalie
 * confirmes (POINT_DE_RUPTURE_V2.md, 4.4). Une fenetre est stable si chaque critere y est faux (ni vrai, ni donnees
 * manquantes ; la saturation peut y etre non applicable, P3.6) et si LoadPilot y a lance la charge prevue (P4-QI). Le debut
 * d'une saturation est son genou (P3.7), jamais utilise pour juger la stabilite. Sans point confirme : derniere fenetre
 * stable, borne
 * basse ou "non conclu" si une serie est en cours a la fin.
 */
public final class SustainableCapacity {

    /**
     * Criteres pris en compte : erreurs techniques (P3-ERR), latence severe et refus (seuils de la V1 recalcules), saturation
     * (SAT-OBS, depuis CAP-2).
     */
    public enum Criterion { ERRORS_DEGRADATION, ERRORS_FAILURE, SEVERE_LATENCY, REFUSALS, SATURATION }

    /**
     * SUSTAINABLE_CAPACITY : point confirme ; LOWER_BOUND : aucun point, borne basse ; NOT_CONCLUDED : aucun point, mais une
     * serie en cours a la fin (jamais "au moins", P3.7) ; UNDETERMINED : aucune fenetre stable utile.
     */
    public enum Kind { SUSTAINABLE_CAPACITY, LOWER_BOUND, NOT_CONCLUDED, UNDETERMINED }

    /** Unite de l'encadrement : operations lancees, ou tentatives (auxiliaires comprises) si le debut est limite par LoadPilot. */
    public enum BoundUnit { OPERATIONS, ATTEMPTS }

    public record WindowResult(int index, Status errorsDegradation, Status errorsFailure, Status severeLatency, Status refusals,
            SaturationCriterion.Status saturation, InjectionFidelity.Status injection, boolean stable) {
    }

    /** onsetFromFirstTrueWindow : saturation confirmee sans genou calculable, debut pris a la premiere fenetre vraie. */
    public record CriterionSeries(Criterion criterion, boolean confirmed, Integer onsetWindow, Integer confirmedWindow, int unfinishedTrueWindows,
            boolean onsetFromFirstTrueWindow) {
    }

    /**
     * Serie de saturation deja calculee (SAT-OBS) : debut = genou, ou premiere fenetre vraie si le genou n'est pas calculable
     * (onsetFromFirstTrueWindow) ; unfinishedTrueWindows > 0 pour une serie en cours a la fin.
     */
    public record SaturationSeries(boolean confirmed, Integer onsetWindow, boolean onsetFromFirstTrueWindow, Integer confirmedWindow,
            int unfinishedTrueWindows) {

        public static final SaturationSeries NONE = new SaturationSeries(false, null, false, null, 0);

        /** Debut de la serie confirmee : le genou, sinon la premiere fenetre vraie. */
        public static SaturationSeries of(SaturationCriterion.Result r) {
            if (r.kind() != SaturationCriterion.Kind.CONFIRMED) {
                return new SaturationSeries(false, null, false, null, r.series().unfinishedTrueWindows());
            }
            boolean fallback = r.knee() == null;
            return new SaturationSeries(true, fallback ? r.series().onsetWindow() : r.knee().kneeWindow(), fallback,
                    r.series().confirmedWindow(), 0);
        }
    }

    /**
     * kind et valeur ; window : fenetre de la valeur (derniere stable, avant le debut s'il y en a un) ;
     * onset* : debut de l'anomalie ; lower / upper : encadrement dans boundUnit (null sans point confirme).
     */
    public record Result(Kind kind, Integer window, Double capacity, Integer onsetWindow, List<Criterion> onsetCriteria,
            boolean onsetLimitedByLoadPilot, Double lowerBound, Double upperBound, BoundUnit boundUnit, List<CriterionSeries> criteria,
            List<WindowResult> windows, List<Integer> stableWindows, List<Integer> excludedByInjection, boolean truncated) {
    }

    private SustainableCapacity() {
    }

    /**
     * Synthese des fenetres firstIndex a lastIndex. errorsDegradation / errorsFailure : statuts de P3-ERR ; saturation et
     * saturationSeries : SAT-OBS ; injection : statuts de P4-QI ; une fenetre absente de "windows" est absente de l'historique.
     */
    public static Result analyze(Map<Integer, CapacityWindow> windows, Map<Integer, Status> errorsDegradation, Map<Integer, Status> errorsFailure,
            Map<Integer, SaturationCriterion.Status> saturation, SaturationSeries saturationSeries, Map<Integer, InjectionFidelity.Status> injection,
            Long referenceP95Ms, int firstIndex, int lastIndex) {
        Map<Criterion, TechnicalErrorCriterion.SeriesTracker> trackers = new EnumMap<>(Criterion.class);
        for (Criterion c : List.of(Criterion.ERRORS_DEGRADATION, Criterion.ERRORS_FAILURE, Criterion.SEVERE_LATENCY, Criterion.REFUSALS)) {
            trackers.put(c, new TechnicalErrorCriterion.SeriesTracker());
        }
        List<WindowResult> rows = new ArrayList<>();
        List<Integer> stable = new ArrayList<>();
        List<Integer> excluded = new ArrayList<>();
        for (int k = firstIndex; k <= lastIndex; k++) {
            CapacityWindow w = windows.get(k);
            Status deg = w == null ? Status.ABSENT : errorsDegradation.getOrDefault(k, Status.DM);
            Status fail = w == null ? Status.ABSENT : errorsFailure.getOrDefault(k, Status.DM);
            Status latency = severeLatency(w, referenceP95Ms);
            Status refusal = refusals(w);
            SaturationCriterion.Status sat = w == null ? SaturationCriterion.Status.ABSENT
                    : saturation.getOrDefault(k, SaturationCriterion.Status.DM);
            InjectionFidelity.Status inj = w == null ? null : injection.get(k);
            boolean isStable = w != null && deg == Status.F && fail == Status.F && latency == Status.F && refusal == Status.F
                    && (sat == SaturationCriterion.Status.F || sat == SaturationCriterion.Status.NA) && inj == InjectionFidelity.Status.NORMAL;
            if (isStable) stable.add(k);
            if (inj == InjectionFidelity.Status.LIMITED_BY_LOADPILOT) excluded.add(k);
            trackers.get(Criterion.ERRORS_DEGRADATION).accept(k, deg);
            trackers.get(Criterion.ERRORS_FAILURE).accept(k, fail);
            trackers.get(Criterion.SEVERE_LATENCY).accept(k, latency);
            trackers.get(Criterion.REFUSALS).accept(k, refusal);
            rows.add(new WindowResult(k, deg, fail, latency, refusal, sat, inj, isStable));
        }

        List<CriterionSeries> criteria = new ArrayList<>();
        Integer onset = null;
        boolean truncated = false;
        for (Map.Entry<Criterion, TechnicalErrorCriterion.SeriesTracker> e : trackers.entrySet()) {
            TechnicalErrorCriterion.Series s = e.getValue().series();
            criteria.add(new CriterionSeries(e.getKey(), s.confirmed(), s.onsetWindow(), s.confirmedWindow(), s.unfinishedTrueWindows(), false));
        }
        criteria.add(new CriterionSeries(Criterion.SATURATION, saturationSeries.confirmed(), saturationSeries.onsetWindow(),
                saturationSeries.confirmedWindow(), saturationSeries.unfinishedTrueWindows(), saturationSeries.onsetFromFirstTrueWindow()));
        for (CriterionSeries s : criteria) {
            if (s.confirmed() && (onset == null || s.onsetWindow() < onset)) onset = s.onsetWindow();
            truncated |= !s.confirmed() && s.unfinishedTrueWindows() > 0;
        }
        List<Criterion> onsetCriteria = new ArrayList<>();
        for (CriterionSeries s : criteria) if (s.confirmed() && s.onsetWindow().equals(onset)) onsetCriteria.add(s.criterion());

        if (onset != null) {
            final int start = onset;
            Integer last = stable.stream().filter(k -> k < start).reduce((a, b) -> b).orElse(null);
            boolean onsetLimited = injection.get(start) == InjectionFidelity.Status.LIMITED_BY_LOADPILOT;
            if (last == null) {
                return new Result(Kind.UNDETERMINED, null, null, start, onsetCriteria, onsetLimited, null, null, null, criteria, rows, stable,
                        excluded, false);
            }
            CapacityWindow lw = windows.get(last);
            CapacityWindow ow = windows.get(start);
            BoundUnit unit = onsetLimited ? BoundUnit.ATTEMPTS : BoundUnit.OPERATIONS;
            double lower = unit == BoundUnit.ATTEMPTS ? lw.attemptsPerSecond() : lw.launchedPerSecond();
            double upper = unit == BoundUnit.ATTEMPTS ? ow.attemptsPerSecond() : ow.launchedPerSecond();
            return new Result(Kind.SUSTAINABLE_CAPACITY, last, lw.launchedPerSecond(), start, onsetCriteria, onsetLimited, lower, upper, unit,
                    criteria, rows, stable, excluded, false);
        }
        if (stable.isEmpty()) {
            return new Result(Kind.UNDETERMINED, null, null, null, List.of(), false, null, null, null, criteria, rows, stable, excluded, truncated);
        }
        int last = stable.get(stable.size() - 1);
        return new Result(truncated ? Kind.NOT_CONCLUDED : Kind.LOWER_BOUND, last, windows.get(last).launchedPerSecond(), null, List.of(),
                false, null, null, null, criteria, rows, stable, excluded, truncated);
    }

    /** Latence severe (seuils de la V1) : P95 > 3 x reference et > reference + 200 ms ; DM sans reference ou sous 20 reponses. */
    static Status severeLatency(CapacityWindow w, Long referenceP95Ms) {
        if (w == null) return Status.ABSENT;
        if (w.partial() || referenceP95Ms == null || w.latencyP95Ms() == null || w.latencySamples() < MIN_LATENCY_SAMPLES) return Status.DM;
        long p95 = w.latencyP95Ms();
        return p95 > LATENCY_FACTOR * referenceP95Ms && p95 > referenceP95Ms + LATENCY_MARGIN_MS ? Status.V : Status.F;
    }

    /** Refus (seuil de la V1) : 20 x refus >= operations ; DM sous 20 operations. */
    static Status refusals(CapacityWindow w) {
        if (w == null) return Status.ABSENT;
        if (w.partial() || w.operations() < MIN_OPERATIONS) return Status.DM;
        return Math.multiplyExact((long) REFUSAL_DIVISOR, w.refusals()) >= w.operations() ? Status.V : Status.F;
    }
}

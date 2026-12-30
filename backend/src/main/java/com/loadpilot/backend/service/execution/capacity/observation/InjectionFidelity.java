package com.loadpilot.backend.service.execution.capacity.observation;

import static com.loadpilot.backend.service.execution.capacity.observation.InjectionFidelitySettings.CATCH_UP_RATIO;
import static com.loadpilot.backend.service.execution.capacity.observation.InjectionFidelitySettings.FIRST_REFERENCE_WINDOW;
import static com.loadpilot.backend.service.execution.capacity.observation.InjectionFidelitySettings.GC_PERCENT;
import static com.loadpilot.backend.service.execution.capacity.observation.InjectionFidelitySettings.INJECTOR_CPU_PERCENT;
import static com.loadpilot.backend.service.execution.capacity.observation.InjectionFidelitySettings.LAST_REFERENCE_WINDOW;
import static com.loadpilot.backend.service.execution.capacity.observation.InjectionFidelitySettings.LIMITED_RATIO;
import static com.loadpilot.backend.service.execution.capacity.observation.InjectionFidelitySettings.LOAD_LEVELS_PER_WINDOW;
import static com.loadpilot.backend.service.execution.capacity.observation.InjectionFidelitySettings.MIN_EXPECTED_OPERATIONS;
import static com.loadpilot.backend.service.execution.capacity.observation.InjectionFidelitySettings.TOLERANCE_OPERATIONS;
import static com.loadpilot.backend.service.execution.capacity.observation.InjectionFidelitySettings.TRANSITION_WINDOW;
import static com.loadpilot.backend.service.execution.capacity.observation.InjectionFidelitySettings.WAKE_LAG_FLOOR_MS;
import static com.loadpilot.backend.service.execution.capacity.observation.InjectionFidelitySettings.WAKE_LAG_REFERENCE_PERCENT;

import java.util.ArrayList;
import java.util.List;

/**
 * Fidelite d'injection du mode stress V2, en observation (P4-QI) : fonction pure et deterministe. Pour chaque fenetre,
 * Qi = operations lancees / (debit offert moyen x duree) et un statut ; a cote, des indices de cause sans verdict.
 * Une fenetre limitee par LoadPilot dit que LoadPilot n'a pas lance la charge prevue : le deficit vient de lui, pas
 * de la cible (POINT_DE_RUPTURE_V2.md, 7.3 et P4-QI).
 */
public final class InjectionFidelity {

    public enum Status { NORMAL, LIMITED_BY_LOADPILOT, CATCH_UP, NOT_JUDGED }

    public enum NotJudged { PARTIAL_WINDOW, LOAD_LEVELS_MISSING, TOO_FEW_EXPECTED }

    /**
     * Indices de cause d'une fenetre, sans verdict ; null = mesure indisponible. wakeLagHigh : retard de reveil (P95)
     * au-dela du seuil ; injectorCpuHigh, gcHigh : seuils de la sante de LoadPilot.
     */
    public record Hints(Boolean poolBehind, long lateTakes, Long wakeLagP95Us, Boolean wakeLagHigh, Double injectorCpuMaxPct,
            Boolean injectorCpuHigh, Double gcPctMax, Boolean gcHigh, long auxiliaryLaunched, long notSent, Integer activeVirtualUsersLast) {
    }

    /** expected et qi sont null si la consigne n'a pas ete notee ; qi est donne meme pour une fenetre non jugee. */
    public record WindowResult(int index, Double expected, long launched, Double qi, Status status, NotJudged notJudged, boolean transition,
            Hints hints) {
    }

    /**
     * Synthese sur les fenetres jugees : overallQi = somme des lancees / somme des attendues ; minQi et sa fenetre ;
     * fenetres limitees par LoadPilot, la premiere d'entre elles, et fenetres de rattrapage. null sans fenetre jugee.
     */
    public record Summary(int judgedWindows, Double overallQi, Double minQi, Integer minQiWindow, int limitedWindows,
            Integer firstLimitedWindow, int catchUpWindows) {
    }

    /** referenceP95Ms : le plus haut P95 des fenetres 2 a 7, null s'il manque ; wakeLagThresholdUs : seuil applique. */
    public record Result(List<WindowResult> windows, Summary summary, Long referenceP95Ms, long wakeLagThresholdUs) {
    }

    private InjectionFidelity() {
    }

    /** Analyse des fenetres presentes, dans l'ordre de leur index. */
    public static Result analyze(List<InjectionWindow> windows) {
        Long referenceP95 = null;
        for (InjectionWindow w : windows) {
            if (w.index() >= FIRST_REFERENCE_WINDOW && w.index() <= LAST_REFERENCE_WINDOW && w.latencyP95Ms() != null) {
                referenceP95 = referenceP95 == null ? w.latencyP95Ms() : Math.max(referenceP95, w.latencyP95Ms());
            }
        }
        long thresholdUs = wakeLagThresholdUs(referenceP95);

        List<WindowResult> results = new ArrayList<>();
        int judged = 0;
        long launchedSum = 0;
        double expectedSum = 0;
        Double minQi = null;
        Integer minQiWindow = null;
        int limited = 0;
        Integer firstLimited = null;
        int catchUp = 0;
        for (InjectionWindow w : windows) {
            WindowResult r = judge(w, thresholdUs);
            results.add(r);
            if (r.status() == Status.NOT_JUDGED) continue;
            judged++;
            launchedSum += r.launched();
            expectedSum += r.expected();
            if (minQi == null || r.qi() < minQi) {
                minQi = r.qi();
                minQiWindow = r.index();
            }
            if (r.status() == Status.LIMITED_BY_LOADPILOT) {
                limited++;
                if (firstLimited == null) firstLimited = r.index();
            } else if (r.status() == Status.CATCH_UP) {
                catchUp++;
            }
        }
        Summary summary = new Summary(judged, judged == 0 ? null : launchedSum / expectedSum, minQi, minQiWindow, limited, firstLimited,
                catchUp);
        return new Result(results, summary, referenceP95, thresholdUs);
    }

    /** Seuil du retard de reveil : max(20 ms, 10 % du P95 de reference), en microsecondes, calcule en entiers (arrondi superieur). */
    static long wakeLagThresholdUs(Long referenceP95Ms) {
        long floorUs = Math.multiplyExact(WAKE_LAG_FLOOR_MS, 1000L);
        long shareUs = referenceP95Ms == null ? 0
                : Math.ceilDiv(Math.multiplyExact(Math.multiplyExact(referenceP95Ms, 1000L), (long) WAKE_LAG_REFERENCE_PERCENT), 100L);
        return Math.max(floorUs, shareUs);
    }

    static WindowResult judge(InjectionWindow w, long wakeLagThresholdUs) {
        Double expected = w.offeredRpsMean() == null ? null : w.offeredRpsMean() * w.durationMs() / 1000.0;
        Double qi = expected == null || expected <= 0 ? null : w.launched() / expected;
        NotJudged notJudged = w.partial() ? NotJudged.PARTIAL_WINDOW
                : w.loadLevelsNoted() < LOAD_LEVELS_PER_WINDOW || expected == null ? NotJudged.LOAD_LEVELS_MISSING
                : expected < MIN_EXPECTED_OPERATIONS ? NotJudged.TOO_FEW_EXPECTED
                : null;
        Status status;
        if (notJudged != null) {
            status = Status.NOT_JUDGED;
        } else if (w.launched() < LIMITED_RATIO * expected - TOLERANCE_OPERATIONS) {
            status = Status.LIMITED_BY_LOADPILOT;
        } else if (w.launched() > CATCH_UP_RATIO * expected + TOLERANCE_OPERATIONS) {
            status = Status.CATCH_UP;
        } else {
            status = Status.NORMAL;
        }
        Hints hints = new Hints(w.poolBehind(), w.lateTakes(), w.wakeLagP95Us(),
                w.wakeLagP95Us() == null ? null : w.wakeLagP95Us() > wakeLagThresholdUs,
                w.injectorCpuMaxPct(), w.injectorCpuMaxPct() == null ? null : w.injectorCpuMaxPct() >= INJECTOR_CPU_PERCENT,
                w.gcPctMax(), w.gcPctMax() == null ? null : w.gcPctMax() > GC_PERCENT,
                w.auxiliaryLaunched(), w.notSent(), w.activeVirtualUsersLast());
        return new WindowResult(w.index(), expected, w.launched(), qi, status, notJudged, w.index() == TRANSITION_WINDOW, hints);
    }
}

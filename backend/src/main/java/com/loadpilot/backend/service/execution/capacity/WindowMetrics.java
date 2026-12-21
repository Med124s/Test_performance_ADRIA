package com.loadpilot.backend.service.execution.capacity;

import com.loadpilot.backend.service.execution.AuxiliaryKind;
import com.loadpilot.backend.service.execution.LiveStats;
import com.loadpilot.backend.service.execution.StressRamp;
import com.loadpilot.backend.service.monitoring.InjectorTrack;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Lecture P2 d'une fenetre [startSecond, endSecond[ de l'horloge de LiveStats (historique des fenetres) : compteurs et
 * mesures V2 de la fenetre, niveau de charge note, etat du reservoir, lectures de l'injecteur et detail par seconde.
 * Deux bases de temps : une operation lancee est comptee a la seconde de son lancement, un resultat a la seconde de son
 * arrivee. Aucune decision n'en depend.
 */
public record WindowMetrics(int windowIndex, long startSecond, long endSecond, long durationMs, boolean partial, Instant startedAt,
        Instant endedAt, long readAtSecond, LiveStats.Window window, Load load, Boolean poolBehind, Injector injector,
        List<PerSecond> perSecond) {

    /** Version du contenu des mesures (colonnes et JSON), a changer si leur sens change. */
    public static final int MEASURES_VERSION = 1;

    /**
     * Niveau de charge note sur les secondes de la fenetre : debit offert moyen sur "levelsNoted" secondes notees (null
     * si aucune) et VUs actifs a la derniere seconde notee (null si aucune).
     */
    public record Load(Double offeredRpsMean, int levelsNoted, Integer activeVirtualUsersLast) {
    }

    /**
     * Lectures de l'injecteur faites pendant la fenetre (une toutes les 2 s en stress) : chaque valeur est null sans
     * lecture qui la fournit (aucune lecture, ou capteur indisponible).
     */
    public record Injector(int readings, Double processCpuMaxPercent, Double processCpuMeanPercent, Double machineCpuMaxPercent,
            Long gcMillisTotal, Double gcPercentMax, Long heapUsedMaxMb) {
    }

    /**
     * Une seconde de la fenetre : lancees, rejeux apres un 429, resultats, annexes lancees par type, VUs crees, en cours
     * maximal (null sans evenement).
     */
    public record PerSecond(long second, long launched, long throttleReplays, long results, Map<AuxiliaryKind, Long> auxiliaryLaunched,
            long virtualUsersStarted, Long inFlightMax) {
    }

    /**
     * Duree minimale d'une fenetre pour en donner un debit. En dessous (derniere fenetre, partielle, de moins d'une
     * seconde), le debit est indisponible : la duree et les comptes restent enregistres.
     */
    public static final long MIN_RATE_DURATION_MS = 1000;

    /**
     * Compte de la fenetre ramene a la seconde, sur sa duree reelle (5 s pour une fenetre complete) ; null si la fenetre
     * dure moins de MIN_RATE_DURATION_MS.
     */
    public Double rate(long count) {
        return durationMs < MIN_RATE_DURATION_MS ? null : count * 1000.0 / durationMs;
    }

    /**
     * Lit la fenetre [start, end[ : "endNanos" fin reelle (System.nanoTime()) pour une fenetre partielle, sinon la fin de la
     * grille ; "anchor" instant absolu de la seconde 0 de LiveStats. "ramp" et "injector" peuvent etre null.
     */
    static WindowMetrics read(LiveStats live, StressRamp ramp, InjectorTrack injector, int index, long start, long end, long endNanos,
            boolean partial, Instant anchor, long readAtSecond) {
        long startNanos = live.startedNanos() + TimeUnit.SECONDS.toNanos(start);
        long durationMs = Math.max(1, TimeUnit.NANOSECONDS.toMillis(endNanos - startNanos));
        LiveStats.Window window = live.window(start, end);
        List<PerSecond> perSecond = new ArrayList<>((int) (end - start));
        double offered = 0;
        int noted = 0;
        Integer activeLast = null;
        for (long s = start; s < end; s++) {
            LiveStats.Measures m = live.window(s, s + 1).measures();
            Map<AuxiliaryKind, Long> aux = new EnumMap<>(AuxiliaryKind.class);
            for (AuxiliaryKind kind : AuxiliaryKind.values()) aux.put(kind, m.auxiliary(kind).launched());
            perSecond.add(new PerSecond(s, m.launched(), m.throttleReplays(), m.results(), Map.copyOf(aux), m.virtualUsersStarted(),
                    m.inFlightMax()));
            LiveStats.LoadLevel level = live.loadLevelAt(s);
            if (level != null) {
                offered += level.offeredRps();
                noted++;
                activeLast = level.activeVirtualUsers();
            }
        }
        Boolean behind = ramp == null ? null : ramp.poolBehind(start, end);
        return new WindowMetrics(index, start, end, durationMs, partial, anchor.plusMillis(TimeUnit.SECONDS.toMillis(start)),
                anchor.plusMillis(TimeUnit.SECONDS.toMillis(start) + durationMs), readAtSecond, window,
                new Load(noted == 0 ? null : offered / noted, noted, activeLast), behind, injector(injector, startNanos, endNanos),
                List.copyOf(perSecond));
    }

    /** Lectures de l'injecteur datees de [fromNanos, toNanos[. */
    static Injector injector(InjectorTrack track, long fromNanos, long toNanos) {
        if (track == null) return new Injector(0, null, null, null, null, null, null);
        int readings = 0;
        Double cpuMax = null;
        double cpuSum = 0;
        int cpuCount = 0;
        Double machineMax = null;
        Long gcTotal = null;
        Double gcMax = null;
        Long heapMax = null;
        for (InjectorTrack.Reading r : track.readingsSince(fromNanos)) {
            if (r.atNanos() >= toNanos) continue;
            readings++;
            InjectorTrack.Sample s = r.sample();
            if (s.processCpuPercent() != null) {
                cpuMax = cpuMax == null ? s.processCpuPercent() : Math.max(cpuMax, s.processCpuPercent());
                cpuSum += s.processCpuPercent();
                cpuCount++;
            }
            if (s.machineCpuPercent() != null) {
                machineMax = machineMax == null ? s.machineCpuPercent() : Math.max(machineMax, s.machineCpuPercent());
            }
            if (s.gcMillis() != null) gcTotal = (gcTotal == null ? 0 : gcTotal) + s.gcMillis();
            if (s.gcPercent() != null) gcMax = gcMax == null ? s.gcPercent() : Math.max(gcMax, s.gcPercent());
            heapMax = heapMax == null ? s.heapUsedMb() : Math.max(heapMax, s.heapUsedMb());
        }
        return new Injector(readings, cpuMax, cpuCount == 0 ? null : cpuSum / cpuCount, machineMax, gcTotal, gcMax, heapMax);
    }
}

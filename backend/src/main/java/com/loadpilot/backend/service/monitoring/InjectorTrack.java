package com.loadpilot.backend.service.monitoring;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Mesures de LoadPilot pendant une execution : derniere lecture, CPU maximal et saturation. Mesures V2, sans effet sur
 * la V1 : CPU maximal de la machine, temps en GC maximal et historique des lectures datees.
 */
public final class InjectorTrack {

    /**
     * Une lecture : CPU en % de la machine entiere (null si indisponible), memoire en Mo ; temps passe en pause GC depuis
     * la lecture precedente (ms) et sa part de l'intervalle (%), null si non mesure.
     */
    public record Sample(Double processCpuPercent, Double machineCpuPercent, long heapUsedMb, long heapMaxMb, int platformThreads,
            Long gcMillis, Double gcPercent) {

        public Sample(Double processCpuPercent, Double machineCpuPercent, long heapUsedMb, long heapMaxMb, int platformThreads) {
            this(processCpuPercent, machineCpuPercent, heapUsedMb, heapMaxMb, platformThreads, null, null);
        }

        /** La meme lecture avec le temps en GC de l'intervalle. */
        public Sample withGc(Long gcMillis, Double gcPercent) {
            return new Sample(processCpuPercent, machineCpuPercent, heapUsedMb, heapMaxMb, platformThreads, gcMillis, gcPercent);
        }
    }

    /** Lecture datee (System.nanoTime()). */
    public record Reading(long atNanos, Sample sample) {
    }

    /** Lectures gardees : une heure a une lecture toutes les 2 s (mode stress). */
    static final int MAX_READINGS = 1800;

    private final double cpuWarningPercent;
    private Sample latest;
    private Double cpuMaxPercent;
    private int samples;
    private int overloadedSamples;
    private Double machineCpuMaxPercent;
    private Double gcMaxPercent;
    private final ArrayDeque<Reading> readings = new ArrayDeque<>();

    public InjectorTrack(double cpuWarningPercent) {
        this.cpuWarningPercent = cpuWarningPercent;
    }

    /** Lectures consecutives au-dessus du seuil, et System.nanoTime() de la premiere (-1 sans saturation en cours). */
    private int consecutiveOverloaded;
    private long overloadedSinceNanos = -1;

    public void add(Sample sample) {
        add(sample, System.nanoTime());
    }

    /** "atNanos" : System.nanoTime() de la lecture. */
    public synchronized void add(Sample sample, long atNanos) {
        latest = sample;
        samples++;
        readings.addLast(new Reading(atNanos, sample));
        if (readings.size() > MAX_READINGS) readings.removeFirst();
        if (sample.machineCpuPercent() != null) {
            machineCpuMaxPercent = machineCpuMaxPercent == null ? sample.machineCpuPercent()
                    : Math.max(machineCpuMaxPercent, sample.machineCpuPercent());
        }
        if (sample.gcPercent() != null) {
            gcMaxPercent = gcMaxPercent == null ? sample.gcPercent() : Math.max(gcMaxPercent, sample.gcPercent());
        }
        Double cpu = sample.processCpuPercent();
        if (cpu != null) {
            cpuMaxPercent = cpuMaxPercent == null ? cpu : Math.max(cpuMaxPercent, cpu);
            if (cpu >= cpuWarningPercent) overloadedSamples++;
        }
        if (cpu != null && cpu >= cpuWarningPercent) {
            if (consecutiveOverloaded++ == 0) overloadedSinceNanos = atNanos;
        } else {
            consecutiveOverloaded = 0;
            overloadedSinceNanos = -1;
        }
    }

    /** Lectures consecutives du CPU de LoadPilot au-dessus du seuil, jusqu'a la derniere. */
    public synchronized int consecutiveOverloadedSamples() {
        return consecutiveOverloaded;
    }

    /** System.nanoTime() de la premiere lecture de la saturation en cours, -1 sans saturation en cours. */
    public synchronized long overloadedSinceNanos() {
        return overloadedSinceNanos;
    }

    public synchronized Sample latest() {
        return latest;
    }

    public synchronized Double cpuMaxPercent() {
        return cpuMaxPercent;
    }

    /** CPU maximal de la machine entiere pendant ce test (null si jamais lu). */
    public synchronized Double machineCpuMaxPercent() {
        return machineCpuMaxPercent;
    }

    /** Plus grande part d'un intervalle passee en pause GC pendant ce test (null si jamais mesuree). */
    public synchronized Double gcMaxPercent() {
        return gcMaxPercent;
    }

    /** Lectures faites a partir de "fromNanos" (System.nanoTime()), dans l'ordre ; les MAX_READINGS dernieres seulement. */
    public synchronized List<Reading> readingsSince(long fromNanos) {
        List<Reading> since = new ArrayList<>();
        for (Reading r : readings) {
            if (r.atNanos() >= fromNanos) since.add(r);
        }
        return since;
    }

    /** Le CPU de LoadPilot a-t-il atteint le seuil au moins une fois pendant ce test ? */
    public synchronized boolean overloaded() {
        return overloadedSamples > 0;
    }

    public synchronized int samples() {
        return samples;
    }

    public double cpuWarningPercent() {
        return cpuWarningPercent;
    }

    /** Avertissement affiche dans le suivi en direct, ou null si l'injecteur n'a jamais sature. */
    public synchronized String warning() {
        if (overloadedSamples == 0) return null;
        return "Injecteur saturé : le CPU de LoadPilot a atteint " + Math.round(cpuMaxPercent) + " % (seuil "
                + Math.round(cpuWarningPercent) + " %). Les temps de réponse mesurés peuvent être faussés : "
                + "réduisez la charge ou utilisez une machine plus puissante.";
    }
}

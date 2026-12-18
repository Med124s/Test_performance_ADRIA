package com.loadpilot.backend.service.monitoring;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Surveillance de LoadPilot pendant une execution : CPU du processus et de la machine, tas de la JVM, threads. */
@Component
public class InjectorMonitor {

    private static final Logger log = LoggerFactory.getLogger(InjectorMonitor.class);
    public static final int DEFAULT_INTERVAL_SECONDS = 5;

    private final double cpuWarningPercent;

    public InjectorMonitor(@Value("${app.injector.cpu-warning-percent:85}") double cpuWarningPercent) {
        this.cpuWarningPercent = cpuWarningPercent;
    }

    public double cpuWarningPercent() {
        return cpuWarningPercent;
    }

    /** Une lecture du processus LoadPilot. */
    public static InjectorTrack.Sample sample() {
        Double process = null;
        Double machine = null;
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
            process = percent(os.getProcessCpuLoad());
            machine = percent(os.getCpuLoad());
        }
        MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        long max = heap.getMax() > 0 ? heap.getMax() : heap.getCommitted();
        return new InjectorTrack.Sample(process, machine, heap.getUsed() / (1024 * 1024), max / (1024 * 1024),
                ManagementFactory.getThreadMXBean().getThreadCount());
    }

    /**
     * Temps cumule des pauses GC de la JVM (ms) ; les collecteurs concurrents (cycles qui ne bloquent pas les requetes,
     * ex. « G1 Concurrent GC », « ZGC Cycles ») sont exclus. -1 si aucun collecteur ne le donne.
     */
    static long gcPauseMillis() {
        long total = -1;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            String name = gc.getName();
            if (name.contains("Concurrent") || name.contains("Cycles")) continue;
            long time = gc.getCollectionTime();
            if (time >= 0) total = Math.max(0, total) + time;
        }
        return total;
    }

    /** Part (%) d'un intervalle de "intervalNanos" passee en GC, arrondie a 0,1 et bornee a 100 ; null si non mesurable. */
    static Double gcPercent(long gcMillis, long intervalNanos) {
        if (gcMillis < 0 || intervalNanos <= 0) return null;
        double percent = gcMillis * 1_000_000.0 / intervalNanos * 100;
        return Math.min(100.0, Math.round(percent * 10) / 10.0);
    }

    /** Charge [0, 1] en %, arrondie a 0,1 ; null si indisponible (valeur negative). */
    static Double percent(double load) {
        return load < 0 || Double.isNaN(load) ? null : Math.round(load * 1000) / 10.0;
    }

    /** Lecture en cours pour une execution : stop() l'arrete (fin du test). */
    public interface Session {
        void stop();
    }

    /** Demarre la lecture toutes les intervalSeconds (premiere lecture immediate) dans "track". */
    public Session start(InjectorTrack track, int intervalSeconds) {
        long intervalMs = Math.max(1, intervalSeconds) * 1000L;
        Thread thread = Thread.ofVirtual().name("injector-monitor").start(() -> {
            try {
                // Temps en GC entre deux lectures ; la premiere lecture, sans temps en GC, est faite comme avant (aucun
                // delai ajoute), la reference du GC est prise juste apres.
                long previousGc = -1;
                long previousNanos = 0;
                while (!Thread.currentThread().isInterrupted()) {
                    long gc = previousGc < 0 ? -1 : gcPauseMillis();
                    long now = System.nanoTime();
                    Long gcMillis = gc < 0 ? null : gc - previousGc;
                    track.add(sample().withGc(gcMillis, gcMillis == null ? null : gcPercent(gcMillis, now - previousNanos)));
                    previousGc = gc >= 0 ? gc : gcPauseMillis();
                    previousNanos = now;
                    Thread.sleep(intervalMs);
                }
            } catch (InterruptedException e) {
                // Fin du test.
            } catch (RuntimeException e) {
                log.warn("Surveillance de l'injecteur interrompue : {}", e.getClass().getSimpleName());
            }
        });
        return thread::interrupt;
    }

    public InjectorTrack newTrack() {
        return new InjectorTrack(cpuWarningPercent);
    }
}

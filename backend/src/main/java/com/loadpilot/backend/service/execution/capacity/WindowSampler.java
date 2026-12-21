package com.loadpilot.backend.service.execution.capacity;

import com.loadpilot.backend.service.execution.LiveStats;
import com.loadpilot.backend.service.execution.RunningExecutionHandle;
import com.loadpilot.backend.service.execution.StressSettings;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Lecture des fenetres de 5 s d'une execution (historique des fenetres) sur la grille de LiveStats, a partir de la
 * seconde 0 : fenetre k lue GRACE_SECONDS apres sa fin, rattrapage dans l'ordre, derniere fenetre partielle a la fin.
 * Fil virtuel a part ; ne touche jamais a la base, ni a l'etat de StressRamp (lecture seule).
 */
final class WindowSampler {

    private static final Logger log = LoggerFactory.getLogger(WindowSampler.class);

    static final long INTERVAL_MS = 500;
    /** Delai de grace apres la fin d'une fenetre, pour les evenements de sa derniere seconde enregistres un peu apres. */
    static final long GRACE_SECONDS = 1;
    /** Au-dela, la fenetre a pu etre ecrasee dans l'anneau de LiveStats (301 s) : comptee perdue, jamais lue. */
    static final long MAX_READ_DELAY_SECONDS = 290;
    private static final long STOP_JOIN_MS = 5000;
    private static final int W = StressSettings.WINDOW_SECONDS;

    /** Fenetres perdues avant d'etre lues. */
    interface Losses {
        void lost(StressWindowRecorder.LossCause cause, int windowIndex);
    }

    private final RunningExecutionHandle handle;
    private final WindowAssembler assembler;
    private final Losses losses;
    /** Horloge de LiveStats (System::nanoTime, ou horloge simulee des tests) et horloge murale (ms). */
    private final LongSupplier nanoClock;
    private final LongSupplier wallClockMs;
    private int nextIndex;
    private Instant anchor;
    private boolean stepFailed;
    private volatile boolean stopping;
    private Thread thread;

    WindowSampler(RunningExecutionHandle handle, WindowAssembler assembler, Losses losses, LongSupplier nanoClock, LongSupplier wallClockMs) {
        this.handle = handle;
        this.assembler = assembler;
        this.losses = losses;
        this.nanoClock = nanoClock;
        this.wallClockMs = wallClockMs;
    }

    void start() {
        thread = Thread.ofVirtual().name("stress-window-sampler").start(() -> {
            while (!stopping) {
                try {
                    Thread.sleep(INTERVAL_MS);
                } catch (InterruptedException e) {
                    return;
                }
                try {
                    step();
                } catch (RuntimeException e) {
                    // Fenetre relue au passage suivant, ou comptee perdue a la fermeture.
                    if (!stepFailed) log.warn("Historique des fenêtres : lecture en échec ({}), nouvel essai.", e.getClass().getSimpleName());
                    stepFailed = true;
                }
            }
        });
    }

    /** Arrete le fil d'echantillonnage (attente bornee). */
    void stop() {
        stopping = true;
        if (thread == null) return;
        thread.interrupt();
        try {
            if (!thread.join(java.time.Duration.ofMillis(STOP_JOIN_MS))) log.warn("Historique des fenêtres : échantillonnage non arrêté.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Un passage : fenetres terminees depuis GRACE_SECONDS lues dans l'ordre, puis assemblage. */
    synchronized void step() {
        LiveStats live = handle.liveStats();
        if (live == null) return;
        anchor(live);
        long now = live.elapsedSeconds();
        while ((long) (nextIndex + 1) * W + GRACE_SECONDS <= now) {
            readFull(live, now);
        }
        assembler.release();
    }

    /**
     * Fin du test ("endNanos" : fin du moteur, horloge de LiveStats) : fenetres completes restantes, puis la fenetre en
     * cours, partielle, avec sa duree reelle ; ensuite toutes les lignes partent. Appele apres stop().
     */
    synchronized void finish(long endNanos) {
        stopping = true;
        LiveStats live = handle.liveStats();
        if (live != null) {
            anchor(live);
            long now = live.elapsedSeconds();
            long endElapsed = endNanos - live.startedNanos();
            while (TimeUnit.SECONDS.toNanos((long) (nextIndex + 1) * W) <= endElapsed) {
                readFull(live, now);
            }
            long start = (long) nextIndex * W;
            if (TimeUnit.SECONDS.toNanos(start) < endElapsed) {
                long end = Math.min(start + W, (endElapsed + TimeUnit.SECONDS.toNanos(1) - 1) / TimeUnit.SECONDS.toNanos(1));
                read(live, start, end, endNanos, true, now);
            }
        }
        assembler.finish();
    }

    /** Fenetres de la grille deja traitees (lues ou perdues). */
    synchronized int windowsDone() {
        return nextIndex;
    }

    private void readFull(LiveStats live, long now) {
        long start = (long) nextIndex * W;
        read(live, start, start + W, live.startedNanos() + TimeUnit.SECONDS.toNanos(start + W), false, now);
    }

    /** Lit la fenetre nextIndex ; perdue si l'anneau a pu l'ecraser, ou si la lecture echoue a la fermeture. */
    private void read(LiveStats live, long start, long end, long endNanos, boolean partial, long now) {
        int index = nextIndex;
        if (now - end > MAX_READ_DELAY_SECONDS) {
            nextIndex++;
            losses.lost(StressWindowRecorder.LossCause.RING_OVERWRITTEN, index);
            return;
        }
        WindowMetrics metrics;
        try {
            metrics = WindowMetrics.read(live, handle.stressRamp(), handle.injector(), index, start, end, endNanos, partial, anchor, now);
        } catch (RuntimeException e) {
            if (!stopping) throw e;
            nextIndex++;
            losses.lost(StressWindowRecorder.LossCause.READ_FAILED, index);
            return;
        }
        nextIndex++;
        assembler.measured(metrics);
    }

    /** Instant absolu de la seconde 0 de LiveStats, note une seule fois. */
    private void anchor(LiveStats live) {
        if (anchor != null) return;
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(nanoClock.getAsLong() - live.startedNanos());
        anchor = Instant.ofEpochMilli(wallClockMs.getAsLong() - elapsedMs);
    }
}

package com.loadpilot.backend.service.execution;

import java.time.Instant;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Acces de test aux constructions du paquet (horloge simulee, surveillance pas a pas), pour les tests d'autres paquets. */
public final class StressTestSupport {

    private StressTestSupport() {
    }

    /** Compteurs sur l'horloge "clock" (nanosecondes), rattaches a "handle". */
    public static LiveStats liveStats(RunningExecutionHandle handle, LongSupplier clock) {
        LiveStats live = new LiveStats(java.util.List.of(), clock);
        handle.liveStats(live);
        return live;
    }

    /** Montee rattachee a "handle", sur l'horloge "clock" ; reservoir fixe d'un VU. */
    public static StressRamp ramp(RunningExecutionHandle handle, LiveStats live, LongSupplier clock, int maxVirtualUsers, int maxRps) {
        StressRamp ramp = new StressRamp(new StressRamp.Limits(maxVirtualUsers, maxRps, 3600), PacingGate.adjustable(2, clock), live,
                new StressRamp.Pool() {
                    @Override
                    public int virtualUsers() {
                        return 1;
                    }

                    @Override
                    public void add(int count) {
                    }
                });
        handle.stressRamp(ramp);
        return ramp;
    }

    /** Un tick de la montee a la seconde "second". */
    public static void tick(StressRamp ramp, long second) {
        ramp.tick(second);
    }

    /** Surveillance pas a pas : chaque appel fait un passage de BreakpointWatcher.step(). */
    public static Supplier<BreakpointWatcher.Outcome> watcher(RunningExecutionHandle handle, BreakpointWatcher.Observer observer) {
        BreakpointWatcher watcher = new BreakpointWatcher(handle, observer);
        return watcher::step;
    }

    /** "perSecond" reponses 200 par seconde en "ms", de "from" a "to" exclu, au debit offert note "offered". */
    public static void traffic(LiveStats live, java.util.concurrent.atomic.AtomicLong clock, long start, long from, long to, int perSecond,
            long ms, double offered) {
        for (long s = from; s < to; s++) {
            clock.set(start + java.util.concurrent.TimeUnit.SECONDS.toNanos(s));
            live.recordLoadLevel(offered);
            for (int i = 0; i < perSecond; i++) {
                live.requestLaunched();
                live.record(-1, new StepOutcome(null, 200, ms, true, null, Instant.now()));
            }
        }
    }
}

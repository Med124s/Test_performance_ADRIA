package com.loadpilot.backend.service.execution;

import static org.assertj.core.api.Assertions.assertThat;

import com.loadpilot.backend.service.monitoring.InjectorTrack;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * Recepteur passif de BreakpointWatcher (P2) : les decisions de la V1, leur moment et les conditions d'arret sont
 * identiques sans recepteur, avec un recepteur qui enregistre et avec un recepteur qui leve une exception a chaque appel.
 */
class BreakpointWatcherObserverTest {

    private static final long START = 1_000_000_000L;

    private final AtomicLong clock = new AtomicLong(START);
    private final RunningExecutionHandle handle = new RunningExecutionHandle();
    private final LiveStats live = StressTestSupport.liveStats(handle, clock::get);
    private final StressRamp ramp = StressTestSupport.ramp(handle, live, clock::get, 200, 500);

    /** Recepteur qui garde tout ce qu'il recoit. */
    static final class Recording implements BreakpointWatcher.Observer {
        final List<V1WindowSnapshot> judged = new CopyOnWriteArrayList<>();
        final List<BreakpointWatcher.WatchEnd> ends = new CopyOnWriteArrayList<>();

        @Override
        public void onJudged(V1WindowSnapshot snapshot) {
            judged.add(snapshot);
        }

        @Override
        public void onEnded(BreakpointWatcher.WatchEnd end) {
            ends.add(end);
        }
    }

    /** Recepteur en erreur a chaque appel. */
    static final class Throwing implements BreakpointWatcher.Observer {
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public void onJudged(V1WindowSnapshot snapshot) {
            calls.incrementAndGet();
            throw new IllegalStateException("recepteur en panne");
        }

        @Override
        public void onEnded(BreakpointWatcher.WatchEnd end) {
            calls.incrementAndGet();
            throw new IllegalStateException("recepteur en panne");
        }
    }

    private void at(long second) {
        clock.set(START + TimeUnit.SECONDS.toNanos(second));
    }

    /** Une seconde de trafic : "ok" reponses en "ms", "refused" timeouts, au debit offert note "offered". */
    private void second(long s, int ok, long ms, int refused, double offered) {
        at(s);
        live.recordLoadLevel(offered);
        for (int i = 0; i < ok; i++) live.record(-1, new StepOutcome(null, 200, ms, true, null, Instant.now()));
        for (int i = 0; i < refused; i++) {
            live.record(-1, new StepOutcome(null, null, 10_000, false, "timeout", Instant.now(), null, null, null, null,
                    com.loadpilot.backend.service.http.NetworkErrors.TIMEOUT));
        }
    }

    /** Scenario seconde par seconde ; trois surveillances en parallele sur les memes compteurs, decisions comparees a chaque pas. */
    private Recording runAndCompare(long lastSecond, Consumer<Long> trafficAt) {
        BreakpointWatcher plain = new BreakpointWatcher(handle);
        Recording recording = new Recording();
        BreakpointWatcher observed = new BreakpointWatcher(handle, recording);
        Throwing throwing = new Throwing();
        BreakpointWatcher failing = new BreakpointWatcher(handle, throwing);
        List<String> decisions = new ArrayList<>();
        for (long s = 0; s <= lastSecond; s++) {
            trafficAt.accept(s);
            at(s);
            // Plusieurs passages par seconde, comme toutes les 500 ms.
            for (int pass = 0; pass < 2; pass++) {
                BreakpointWatcher.Outcome a = plain.step();
                BreakpointWatcher.Outcome b = observed.step();
                BreakpointWatcher.Outcome c = failing.step();
                assertThat(b).as("seconde %d, avec recepteur", s).isEqualTo(a);
                assertThat(c).as("seconde %d, recepteur en erreur", s).isEqualTo(a);
                if (a != null) {
                    decisions.add(s + ":" + a);
                    observed.ended(BreakpointWatcher.WatchEnd.of(a));
                    return recording;
                }
            }
        }
        assertThat(throwing.calls.get()).as("recepteur appele a chaque fenetre jugee malgre ses erreurs").isEqualTo(recording.judged.size());
        return recording;
    }

    @Test
    void responseTimeRupture_identicalDecision_andOneSnapshotPerJudgedWindow_atItsJudgement() {
        Recording r = runAndCompare(120, s -> {
            if (s < 40) second(s, 2, 100, 0, 2);
            else second(s, 5, s < 60 ? 100 : 700, 0, 5);
        });
        // Rupture : fenetres [60, 65[, [65, 70[, [70, 75[ ; decision a la seconde 75.
        assertThat(r.judged).extracting(V1WindowSnapshot::startSecond).containsExactly(40L, 45L, 50L, 55L, 60L, 65L, 70L);
        assertThat(r.judged).extracting(V1WindowSnapshot::judgedAtSecond).containsExactly(45L, 50L, 55L, 60L, 65L, 70L, 75L);
        assertThat(r.judged).extracting(V1WindowSnapshot::responseTimeStreak).containsExactly(0, 0, 0, 0, 1, 2, 3);
        assertThat(r.judged.get(6).responseTime()).isEqualTo(V1WindowSnapshot.Verdict.TRUE);
        assertThat(r.ends).containsExactly(BreakpointWatcher.WatchEnd.RUPTURED);
    }

    @Test
    void refusalsRupture_identicalDecision() {
        runAndCompare(120, s -> {
            if (s < 40) second(s, 2, 100, 0, 2);
            else second(s, 5, 100, s < 70 ? 0 : 2, 7);
        });
    }

    @Test
    void throughputRupture_identicalDecision() {
        Recording r = runAndCompare(120, s -> {
            if (s < 40) second(s, 2, 100, 0, 2);
            else second(s, 5, 100, 0, s < 55 ? 5 : 20);
        });
        assertThat(r.judged.get(r.judged.size() - 1).throughput()).isEqualTo(V1WindowSnapshot.Verdict.TRUE);
    }

    @Test
    void healthyNoisyTarget_noDecision_identicalOnEveryPass() {
        Recording r = runAndCompare(300, s -> {
            if (s < 40) second(s, 2, 100, 0, 2);
            // Une fenetre lente sur deux : series cassees, jamais de rupture.
            else second(s, 6, (s / 5) % 2 == 0 ? 500 : 100, s % 7 == 0 ? 1 : 0, 6);
        });
        assertThat(r.judged).hasSize((300 - 40) / 5);
        assertThat(r.judged).allMatch(j -> j.responseTimeStreak() <= 1);
    }

    @Test
    void thinWindowsAfterTheBaseline_areNotJudged_withTheirReason() {
        Recording r = runAndCompare(80, s -> {
            if (s < 40) second(s, 2, 100, 0, 2);
            else second(s, 1, 100, 0, 2);
        });
        assertThat(r.judged).isNotEmpty().allSatisfy(j -> {
            assertThat(j.responseTime()).isEqualTo(V1WindowSnapshot.Verdict.NOT_JUDGED);
            assertThat(j.responseTimeReason()).isEqualTo(V1WindowSnapshot.NotJudged.TOO_FEW_RESPONSES);
            assertThat(j.throughputReason()).isEqualTo(V1WindowSnapshot.NotJudged.OFFER_TOO_LOW);
        });
    }

    @Test
    void baselineUnusable_identicalDecision_noWindowJudged() {
        Recording r = runAndCompare(60, s -> second(s, s >= 10 && s < 20 ? 1 : 0, 100, 0, 2));
        assertThat(r.judged).isEmpty();
        assertThat(r.ends).containsExactly(BreakpointWatcher.WatchEnd.BASELINE_UNUSABLE);
    }

    @Test
    void injectorSaturation_inconclusive_identicalDecision() {
        InjectorTrack track = new InjectorTrack(85);
        handle.injector(track);
        Recording r = runAndCompare(80, s -> {
            second(s, s < 40 ? 2 : 5, 100, 0, s < 40 ? 2 : 5);
            // Lectures saturees a 50, 52 et 54 s : non concluant a 54 s.
            if (s >= 50 && s <= 54 && s % 2 == 0) track.add(new InjectorTrack.Sample(95.0, 60.0, 100, 1000, 20), clock.get());
        });
        assertThat(r.ends).containsExactly(BreakpointWatcher.WatchEnd.INCONCLUSIVE);
        assertThat(r.judged).extracting(V1WindowSnapshot::startSecond).containsExactly(40L, 45L);
    }

    @Test
    void rampHoldingAtItsLimit_throughputSuspended_identicalDecision() {
        StressRamp limited = StressTestSupport.ramp(handle, live, clock::get, 200, 8);
        Recording r = runAndCompare(140, s -> {
            at(s);
            StressTestSupport.tick(limited, s);
            second(s, s < 40 ? 2 : 4, 100, 0, limited.offeredRps());
        });
        assertThat(r.judged).anySatisfy(j -> {
            assertThat(j.phase()).isEqualTo(V1WindowSnapshot.Phase.HOLD);
            assertThat(j.limit()).isEqualTo(StressRamp.Limit.TARGET_RPS);
            assertThat(j.throughputReason()).isEqualTo(V1WindowSnapshot.NotJudged.RAMP_NOT_RISING);
        });
    }

    // ---- Conditions d'arret, avec le fil de surveillance reel ----

    @Test
    void decision_isDeliveredOnce_andTheEndIsSignalledBeforeIt_withOrWithoutObserver() throws Exception {
        for (int i = 0; i < 40; i++) second(i, 2, 100, 0, 2);
        for (int i = 40; i < 60; i++) second(i, 5, 700, 0, 5);
        at(60);
        for (Recording observer : new Recording[] {null, new Recording()}) {
            List<Object> events = new CopyOnWriteArrayList<>();
            CountDownLatch decided = new CountDownLatch(1);
            BreakpointWatcher.Observer o = observer == null ? null : new BreakpointWatcher.Observer() {
                @Override
                public void onJudged(V1WindowSnapshot snapshot) {
                    observer.onJudged(snapshot);
                }

                @Override
                public void onEnded(BreakpointWatcher.WatchEnd end) {
                    events.add(end);
                }
            };
            BreakpointWatcher.Session session = BreakpointWatcher.start(handle, outcome -> {
                events.add(outcome);
                decided.countDown();
            }, o);
            assertThat(decided.await(5, TimeUnit.SECONDS)).isTrue();
            session.stop();
            List<Object> decisions = events.stream().filter(e -> e instanceof BreakpointWatcher.Outcome).toList();
            assertThat(decisions).hasSize(1).first().isInstanceOf(BreakpointWatcher.Ruptured.class);
            if (observer != null) {
                assertThat(events.get(0)).isEqualTo(BreakpointWatcher.WatchEnd.RUPTURED);
                assertThat(events).hasSize(2);
            }
        }
    }

    @Test
    void stop_withoutDecision_signalsStopped_andWaitsForTheWatcher() {
        for (int i = 0; i < 40; i++) second(i, 2, 100, 0, 2);
        at(41);
        Recording observer = new Recording();
        AtomicInteger outcomes = new AtomicInteger();
        BreakpointWatcher.Session session = BreakpointWatcher.start(handle, o -> outcomes.incrementAndGet(), observer);
        session.stop();
        assertThat(observer.ends).containsExactly(BreakpointWatcher.WatchEnd.STOPPED);
        assertThat(outcomes.get()).isZero();
    }

    @Test
    void stopRequested_endsTheWatch_likeBefore() throws Exception {
        Recording observer = new Recording();
        BreakpointWatcher.Session session = BreakpointWatcher.start(handle, o -> { }, observer);
        handle.requestStop();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (observer.ends.isEmpty() && System.nanoTime() < deadline) Thread.sleep(20);
        assertThat(observer.ends).containsExactly(BreakpointWatcher.WatchEnd.STOPPED);
        session.stop();
    }

    @Test
    void throwingObserver_neverStopsTheDetection_inTheRealWatcherThread() throws Exception {
        for (int i = 0; i < 40; i++) second(i, 2, 100, 0, 2);
        for (int i = 40; i < 60; i++) second(i, 5, 700, 0, 5);
        at(60);
        Throwing throwing = new Throwing();
        CountDownLatch decided = new CountDownLatch(1);
        List<BreakpointWatcher.Outcome> outcomes = new CopyOnWriteArrayList<>();
        BreakpointWatcher.Session session = BreakpointWatcher.start(handle, o -> {
            outcomes.add(o);
            decided.countDown();
        }, throwing);
        assertThat(decided.await(5, TimeUnit.SECONDS)).isTrue();
        session.stop();
        assertThat(outcomes).singleElement().isInstanceOf(BreakpointWatcher.Ruptured.class);
        assertThat(throwing.calls.get()).isGreaterThanOrEqualTo(3);
    }

    @Test
    void sameDecisionAsTheReferenceWatcher_onTheSameData() {
        for (int i = 0; i < 40; i++) second(i, 2, 100, 0, 2);
        for (int i = 40; i < 60; i++) second(i, 5, 700, 0, 5);
        at(60);
        BreakpointWatcher.Outcome reference = new BreakpointWatcher(handle).step();
        BreakpointWatcher.Outcome observed = new BreakpointWatcher(handle, new Recording()).step();
        assertThat(Objects.requireNonNull(observed)).isEqualTo(reference);
    }
}

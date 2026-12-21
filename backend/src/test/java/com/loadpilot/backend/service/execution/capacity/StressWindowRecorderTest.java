package com.loadpilot.backend.service.execution.capacity;

import static org.assertj.core.api.Assertions.assertThat;

import com.loadpilot.backend.service.execution.BreakpointWatcher;
import com.loadpilot.backend.service.execution.LiveStats;
import com.loadpilot.backend.service.execution.RunningExecutionHandle;
import com.loadpilot.backend.service.execution.StressTestSupport;
import com.loadpilot.backend.service.execution.V1WindowSnapshot;
import com.loadpilot.backend.service.execution.capacity.StressWindowRecorder.LossCause;
import com.loadpilot.backend.service.execution.capacity.StressWindowRecorder.Status;
import com.loadpilot.backend.service.execution.capacity.WindowAssembler.V1NotJudged;
import com.loadpilot.backend.service.execution.capacity.WindowAssembler.V1Status;
import com.loadpilot.backend.service.monitoring.InjectorTrack;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Historique des fenetres (P2), avec une horloge simulee et une base en memoire. */
class StressWindowRecorderTest {

    private static final long START = 1_000_000_000L;
    private static final long WALL = Instant.parse("2026-12-19T10:00:00Z").toEpochMilli();
    private static final UUID EXECUTION = UUID.randomUUID();

    private final AtomicLong clock = new AtomicLong(START);
    private final RunningExecutionHandle handle = new RunningExecutionHandle();
    private final LiveStats live = StressTestSupport.liveStats(handle, clock::get);
    private final MemoryStore store = new MemoryStore();
    private final List<StressWindowRecorder> recorders = new ArrayList<>();

    @AfterEach
    void closeAll() {
        store.unblock();
        recorders.forEach(r -> r.close(clock.get()));
    }

    /** Base en memoire, comme StressWindowStore : lignes deja presentes sautees ; pannes et blocage reglables. */
    static final class MemoryStore implements StressWindowRecorder.Store {
        final Map<Integer, WindowAssembler.Row> rows = new java.util.concurrent.ConcurrentSkipListMap<>();
        final List<Integer> batchSizes = new CopyOnWriteArrayList<>();
        final List<Long> attemptsAt = new CopyOnWriteArrayList<>();
        final AtomicInteger failuresLeft = new AtomicInteger();
        volatile boolean alwaysFail;
        /** Ecrit le lot puis echoue une fois (confirmation de validation perdue). */
        volatile boolean commitThenFailOnce;
        volatile CountDownLatch block;
        final List<String> statuses = new CopyOnWriteArrayList<>();
        volatile long finishedWritten = -1;
        volatile long finishedLost = -1;

        @Override
        public void markRecording(UUID executionId) {
            statuses.add(Status.RECORDING.name());
        }

        @Override
        public void insert(UUID executionId, List<WindowAssembler.Row> batch) {
            attemptsAt.add(System.nanoTime());
            CountDownLatch latch = block;
            if (latch != null) {
                try {
                    latch.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (alwaysFail || failuresLeft.getAndUpdate(n -> Math.max(0, n - 1)) > 0) throw new IllegalStateException("base indisponible");
            batchSizes.add(batch.size());
            for (WindowAssembler.Row row : batch) rows.putIfAbsent(row.metrics().windowIndex(), row);
            if (commitThenFailOnce) {
                commitThenFailOnce = false;
                throw new IllegalStateException("confirmation perdue");
            }
        }

        @Override
        public void markFinished(UUID executionId, Status status, long written, long lost) {
            statuses.add(status.name());
            finishedWritten = written;
            finishedLost = lost;
        }

        void unblock() {
            CountDownLatch latch = block;
            if (latch != null) latch.countDown();
        }
    }

    private StressWindowRecorder recorder(int batchRows, long flushMs) {
        StressWindowRecorder r = StressWindowRecorder.start(EXECUTION, handle, store, batchRows, flushMs, clock::get, () -> WALL, false);
        recorders.add(r);
        return r;
    }

    private void at(double second) {
        clock.set(START + (long) (second * 1e9));
    }

    private void traffic(long from, long to, int perSecond, long ms, double offered) {
        StressTestSupport.traffic(live, clock, START, from, to, perSecond, ms, offered);
    }

    /** Secondes [from, to[ : trafic, passage de la surveillance (si donnee) puis de l'echantillonnage, a chaque seconde. */
    private void run(StressWindowRecorder r, Supplier<BreakpointWatcher.Outcome> watcher, long from, long to, int perSecond, long ms,
            double offered, List<BreakpointWatcher.Outcome> outcomes) {
        for (long s = from; s < to; s++) {
            traffic(s, s + 1, perSecond, ms, offered);
            if (watcher != null) {
                BreakpointWatcher.Outcome o = watcher.get();
                if (o != null && outcomes != null) outcomes.add(o);
            }
            r.sample();
        }
    }

    private static void awaitTrue(java.util.function.BooleanSupplier condition, long timeoutMs) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(10);
        assertThat(condition.getAsBoolean()).as("condition attendue en %d ms", timeoutMs).isTrue();
    }

    // ---- Fenetres et partie V1 ----

    @Test
    void healthyRun_everyWindowWritten_inOrder_withItsV1Part_andTheLastPartialWindowFlushed() {
        StressWindowRecorder r = recorder(6, 60_000);
        StressTestSupport.ramp(handle, live, clock::get, 200, 500);
        Supplier<BreakpointWatcher.Outcome> watcher = StressTestSupport.watcher(handle, r.v1Observer());
        run(r, watcher, 0, 40, 2, 100, 2, null);
        run(r, watcher, 40, 62, 5, 100, 5, null);
        r.v1Observer().onEnded(BreakpointWatcher.WatchEnd.STOPPED);
        at(61.5);
        r.close(clock.get());

        assertThat(store.rows.keySet()).containsExactly(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12);
        assertThat(r.status()).isEqualTo(Status.COMPLETE);
        assertThat(r.lost()).isEmpty();
        assertThat(store.statuses).containsExactly("RECORDING", "COMPLETE");
        assertThat(store.finishedWritten).isEqualTo(13);
        assertThat(store.finishedLost).isZero();

        for (int i = 0; i <= 7; i++) {
            WindowAssembler.Row row = store.rows.get(i);
            assertThat(row.v1Status()).isEqualTo(V1Status.NOT_JUDGED);
            assertThat(row.v1NotJudged()).isEqualTo(V1NotJudged.BEFORE_BASELINE_END);
            assertThat(row.v1Phase()).isEqualTo(i < 2 ? V1WindowSnapshot.Phase.WARMUP : V1WindowSnapshot.Phase.BASELINE);
        }
        for (int i = 8; i <= 11; i++) {
            WindowAssembler.Row row = store.rows.get(i);
            assertThat(row.v1Status()).as("fenetre %d", i).isEqualTo(V1Status.JUDGED);
            assertThat(row.v1().startSecond()).isEqualTo(i * 5L);
            assertThat(row.v1().judgedAtSecond()).isEqualTo(i * 5L + 5);
        }
        WindowAssembler.Row partial = store.rows.get(12);
        assertThat(partial.metrics().partial()).isTrue();
        assertThat(partial.metrics().startSecond()).isEqualTo(60);
        assertThat(partial.metrics().endSecond()).isEqualTo(62);
        assertThat(partial.metrics().durationMs()).isEqualTo(1500);
        assertThat(partial.v1NotJudged()).isEqualTo(V1NotJudged.PARTIAL_WINDOW);

        WindowMetrics w8 = store.rows.get(8).metrics();
        assertThat(w8.startSecond()).isEqualTo(40);
        assertThat(w8.endSecond()).isEqualTo(45);
        assertThat(w8.durationMs()).isEqualTo(5000);
        assertThat(w8.window().measures().launched()).isEqualTo(25);
        assertThat(w8.window().measures().results()).isEqualTo(25);
        assertThat(w8.rate(w8.window().measures().launched())).isEqualTo(5.0);
        assertThat(w8.load().offeredRpsMean()).isEqualTo(5.0);
        assertThat(w8.load().levelsNoted()).isEqualTo(5);
        assertThat(w8.perSecond()).extracting(WindowMetrics.PerSecond::second).containsExactly(40L, 41L, 42L, 43L, 44L);
        assertThat(w8.perSecond()).allMatch(s -> s.launched() == 5 && s.results() == 5);
        assertThat(w8.startedAt()).isEqualTo(Instant.ofEpochMilli(WALL).plusSeconds(40));
        assertThat(w8.endedAt()).isEqualTo(Instant.ofEpochMilli(WALL).plusSeconds(45));
        assertThat(w8.readAtSecond()).as("lue une seconde apres sa fin").isEqualTo(46);
    }

    @ParameterizedTest(name = "fenetre partielle de {0} ms")
    @CsvSource({"400, 1", "999, 1", "1000, 1", "1500, 2"})
    void partialWindow_ratesOnItsRealDuration_nullUnderOneSecond_durationAndCountsKept(long durationMs, int secondsCounted) {
        StressWindowRecorder r = recorder(6, 60_000);
        run(r, null, 0, 62, 5, 100, 5, null);
        r.v1Observer().onEnded(BreakpointWatcher.WatchEnd.STOPPED);
        r.close(START + TimeUnit.MILLISECONDS.toNanos(60_000 + durationMs));

        assertThat(store.rows.keySet()).hasSize(13);
        WindowMetrics w = store.rows.get(12).metrics();
        assertThat(w.partial()).isTrue();
        assertThat(w.durationMs()).isEqualTo(durationMs);
        assertThat(w.endedAt()).isEqualTo(Instant.ofEpochMilli(WALL).plusMillis(60_000 + durationMs));
        long count = 5L * secondsCounted;
        LiveStats.Measures x = w.window().measures();
        assertThat(x.launched()).isEqualTo(count);
        assertThat(x.results()).isEqualTo(count);
        assertThat(w.window().requests()).isEqualTo(count);
        if (durationMs < 1000) {
            assertThat(w.rate(x.launched())).as("debit indisponible sous une seconde").isNull();
        } else {
            assertThat(w.rate(x.launched())).isEqualTo(count * 1000.0 / durationMs);
        }
        // Fenetres completes : 5 s, debit = compte / 5, comme avant.
        for (int i = 0; i < 12; i++) {
            WindowMetrics full = store.rows.get(i).metrics();
            assertThat(full.partial()).isFalse();
            assertThat(full.durationMs()).isEqualTo(5000);
            long launched = full.window().measures().launched();
            assertThat(full.rate(launched)).isEqualTo(launched / 5.0);
        }
    }

    @Test
    void fullWindowRate_isBitForBitTheFormerOne() {
        WindowMetrics full = new WindowMetrics(8, 40, 45, 5000, false, null, null, 46, null, null, null, null, List.of());
        long differences = 0;
        for (long count = 0; count <= 2_000_000; count++) {
            double former = count / (Math.max(1000, 5000) / 1000.0);
            if (Double.doubleToRawLongBits(full.rate(count)) != Double.doubleToRawLongBits(former)) differences++;
        }
        assertThat(differences).isZero();
    }

    @Test
    void valuesWithoutBasis_areNull_countsAreZero_neverASentinel() {
        StressWindowRecorder r = recorder(6, 60_000);
        at(7);
        r.sample();
        r.v1Observer().onEnded(BreakpointWatcher.WatchEnd.STOPPED);
        r.close(clock.get());
        WindowMetrics w0 = store.rows.get(0).metrics();
        assertThat(w0.window().measures().latencySamples()).isZero();
        assertThat(w0.window().measures().p95Ms()).isNull();
        assertThat(w0.window().measures().inFlightMax()).isNull();
        assertThat(w0.load().offeredRpsMean()).isNull();
        assertThat(w0.load().levelsNoted()).isZero();
        assertThat(w0.injector().readings()).isZero();
        assertThat(w0.injector().processCpuMaxPercent()).isNull();
        assertThat(w0.poolBehind()).as("pas de montee rattachee").isNull();
    }

    @Test
    void injectorReadings_areAttachedToTheirWindow_unavailableSensorStaysNull() {
        InjectorTrack track = new InjectorTrack(85);
        handle.injector(track);
        StressWindowRecorder r = recorder(6, 60_000);
        at(1);
        track.add(new InjectorTrack.Sample(40.0, null, 300, 1000, 20).withGc(12L, 0.6), clock.get());
        at(3);
        track.add(new InjectorTrack.Sample(60.0, null, 350, 1000, 20).withGc(8L, 0.4), clock.get());
        at(6);
        track.add(new InjectorTrack.Sample(null, null, 360, 1000, 20), clock.get());
        at(11);
        r.sample();
        r.v1Observer().onEnded(BreakpointWatcher.WatchEnd.STOPPED);
        r.close(clock.get());
        WindowMetrics.Injector w0 = store.rows.get(0).metrics().injector();
        assertThat(w0.readings()).isEqualTo(2);
        assertThat(w0.processCpuMaxPercent()).isEqualTo(60.0);
        assertThat(w0.processCpuMeanPercent()).isEqualTo(50.0);
        assertThat(w0.machineCpuMaxPercent()).as("capteur indisponible").isNull();
        assertThat(w0.gcMillisTotal()).isEqualTo(20L);
        assertThat(w0.heapUsedMaxMb()).isEqualTo(350L);
        WindowMetrics.Injector w1 = store.rows.get(1).metrics().injector();
        assertThat(w1.readings()).isEqualTo(1);
        assertThat(w1.processCpuMaxPercent()).isNull();
        assertThat(w1.gcMillisTotal()).isNull();
    }

    @Test
    void rupture_windowsAfterTheDecision_areNotJudged_watchEnded_neverReevaluated() {
        StressWindowRecorder r = recorder(6, 60_000);
        StressTestSupport.ramp(handle, live, clock::get, 200, 500);
        Supplier<BreakpointWatcher.Outcome> watcher = StressTestSupport.watcher(handle, r.v1Observer());
        List<BreakpointWatcher.Outcome> outcomes = new ArrayList<>();
        run(r, watcher, 0, 40, 2, 100, 2, null);
        run(r, watcher, 40, 56, 5, 700, 5, outcomes);
        assertThat(outcomes).singleElement().isInstanceOf(BreakpointWatcher.Ruptured.class);
        r.v1Observer().onEnded(BreakpointWatcher.WatchEnd.RUPTURED);
        // Le moteur s'arrete un peu apres ; d'autres reponses arrivent, la surveillance ne juge plus.
        run(r, null, 56, 62, 5, 100, 5, null);
        at(62.2);
        r.close(clock.get());

        assertThat(store.rows.get(8).v1().responseTime()).isEqualTo(V1WindowSnapshot.Verdict.TRUE);
        assertThat(List.of(store.rows.get(8), store.rows.get(9), store.rows.get(10))).extracting(row -> row.v1().responseTimeStreak())
                .containsExactly(1, 2, 3);
        assertThat(store.rows.get(11).v1Status()).isEqualTo(V1Status.NOT_JUDGED);
        assertThat(store.rows.get(11).v1NotJudged()).isEqualTo(V1NotJudged.WATCH_ENDED);
        assertThat(store.rows.get(12).v1NotJudged()).isEqualTo(V1NotJudged.PARTIAL_WINDOW);
        assertThat(r.status()).isEqualTo(Status.COMPLETE);
    }

    @Test
    void v1Verdict_isTheOneSeenAtJudgement_evenIfTheWindowChangesBeforeItsP2Reading() {
        StressWindowRecorder r = recorder(6, 60_000);
        StressTestSupport.ramp(handle, live, clock::get, 200, 500);
        Supplier<BreakpointWatcher.Outcome> watcher = StressTestSupport.watcher(handle, r.v1Observer());
        run(r, watcher, 0, 40, 2, 100, 2, null);
        run(r, watcher, 40, 45, 5, 100, 5, null);
        at(45);
        watcher.get();
        // Reponses lentes enregistrees dans la seconde 44 apres le jugement de la V1 (arrivees tardives).
        at(44.9);
        for (int i = 0; i < 30; i++) {
            live.record(-1, new com.loadpilot.backend.service.execution.StepOutcome(null, 200, 2000, true, null, Instant.now()));
        }
        at(46);
        r.sample();
        r.v1Observer().onEnded(BreakpointWatcher.WatchEnd.STOPPED);
        r.close(clock.get());
        WindowAssembler.Row row = store.rows.get(8);
        assertThat(row.v1().completed()).as("ce que la V1 a vu").isEqualTo(25);
        assertThat(row.v1().responseTime()).isEqualTo(V1WindowSnapshot.Verdict.FALSE);
        assertThat(row.metrics().window().requests()).as("relu par P2 une seconde plus tard").isEqualTo(55);
    }

    @Test
    void lateWatch_delaysTheRows_withoutLossNorFalseNotJudged() {
        StressWindowRecorder r = recorder(1, 60_000);
        StressTestSupport.ramp(handle, live, clock::get, 200, 500);
        Supplier<BreakpointWatcher.Outcome> watcher = StressTestSupport.watcher(handle, r.v1Observer());
        run(r, null, 0, 40, 2, 100, 2, null);
        run(r, null, 40, 60, 5, 100, 5, null);
        assertThat(r.written()).as("fenetres 0 a 7 seulement : la V1 n'a pas encore juge 8 et plus").isLessThanOrEqualTo(8);
        at(60);
        watcher.get();
        r.sample();
        r.v1Observer().onEnded(BreakpointWatcher.WatchEnd.STOPPED);
        r.close(clock.get());
        assertThat(store.rows.keySet()).containsExactly(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11);
        for (int i = 8; i <= 11; i++) assertThat(store.rows.get(i).v1Status()).isEqualTo(V1Status.JUDGED);
    }

    @Test
    void baselineUnusable_laterWindowsCarryThatReason() {
        StressWindowRecorder r = recorder(6, 60_000);
        StressTestSupport.ramp(handle, live, clock::get, 200, 500);
        Supplier<BreakpointWatcher.Outcome> watcher = StressTestSupport.watcher(handle, r.v1Observer());
        List<BreakpointWatcher.Outcome> outcomes = new ArrayList<>();
        run(r, watcher, 0, 41, 0, 100, 2, outcomes);
        assertThat(outcomes).first().isInstanceOf(BreakpointWatcher.BaselineUnusable.class);
        r.v1Observer().onEnded(BreakpointWatcher.WatchEnd.BASELINE_UNUSABLE);
        run(r, null, 41, 47, 0, 100, 2, null);
        at(47);
        r.close(clock.get());
        assertThat(store.rows.get(8).v1NotJudged()).isEqualTo(V1NotJudged.BASELINE_UNUSABLE);
        assertThat(store.rows.get(9).v1NotJudged()).isEqualTo(V1NotJudged.PARTIAL_WINDOW);
    }

    @Test
    void watchEndNeverConfirmed_rowsStillFlushedAtClose_asWatchEnded() {
        StressWindowRecorder r = recorder(6, 60_000);
        run(r, null, 0, 50, 2, 100, 2, null);
        at(50);
        r.close(clock.get());
        assertThat(store.rows.keySet()).containsExactly(0, 1, 2, 3, 4, 5, 6, 7, 8, 9);
        assertThat(store.rows.get(9).v1NotJudged()).isEqualTo(V1NotJudged.WATCH_ENDED);
    }

    // ---- Pertes, ecriture, doublons ----

    @Test
    void windowsReadTooLate_areCountedLost_neverReadFromAnOverwrittenRing() {
        StressWindowRecorder r = recorder(6, 60_000);
        run(r, null, 0, 1, 2, 100, 2, null);
        traffic(1, 400, 2, 100, 2);
        at(400);
        r.sample();
        r.v1Observer().onEnded(BreakpointWatcher.WatchEnd.STOPPED);
        r.close(clock.get());
        // Lue a 400 s : fenetre lue si 400 - fin <= 290, donc fin >= 110.
        assertThat(store.rows.keySet().stream().min(Integer::compare)).contains(21);
        assertThat(r.lost()).containsEntry(LossCause.RING_OVERWRITTEN, 21L);
        assertThat(r.status()).isEqualTo(Status.INCOMPLETE);
        assertThat(store.finishedLost).isEqualTo(21);
    }

    @Test
    void writes_byBatchesOfSixRows_oneTransactionEach() throws Exception {
        StressWindowRecorder r = recorder(6, 60_000);
        run(r, null, 0, 31, 2, 100, 2, null);
        // Fenetres 0 a 4 lues (lecture a fin + 1 s) : pas encore de lot.
        Thread.sleep(200);
        assertThat(store.batchSizes).isEmpty();
        run(r, null, 31, 36, 2, 100, 2, null);
        awaitTrue(() -> store.batchSizes.size() == 1, 2000);
        assertThat(store.batchSizes).containsExactly(6);
        r.v1Observer().onEnded(BreakpointWatcher.WatchEnd.STOPPED);
        at(37);
        r.close(clock.get());
        assertThat(store.batchSizes).containsExactly(6, 2);
        assertThat(store.rows).hasSize(8);
    }

    @Test
    void writes_atTheFlushInterval_withFewerRows() throws Exception {
        StressWindowRecorder r = recorder(6, 200);
        run(r, null, 0, 12, 2, 100, 2, null);
        awaitTrue(() -> store.rows.size() == 2, 2000);
    }

    @Test
    void databaseDownDuringTheTest_retriesWithBackoff_andLosesNothingOnceBack() throws Exception {
        store.failuresLeft.set(3);
        StressWindowRecorder r = recorder(1, 60_000);
        run(r, null, 0, 7, 2, 100, 2, null);
        awaitTrue(() -> store.rows.size() == 1, 10_000);
        assertThat(r.writeFailures()).isEqualTo(3);
        List<Long> at = store.attemptsAt;
        long first = TimeUnit.NANOSECONDS.toMillis(at.get(1) - at.get(0));
        long second = TimeUnit.NANOSECONDS.toMillis(at.get(2) - at.get(1));
        long third = TimeUnit.NANOSECONDS.toMillis(at.get(3) - at.get(2));
        assertThat(first).isBetween(450L, 900L);
        assertThat(second).isBetween(950L, 1600L);
        assertThat(third).isBetween(1950L, 2800L);
        r.v1Observer().onEnded(BreakpointWatcher.WatchEnd.STOPPED);
        r.close(clock.get());
        assertThat(r.lost()).isEmpty();
        assertThat(r.status()).isEqualTo(Status.COMPLETE);
    }

    @Test
    void backoff_isCappedAtFiveSeconds() {
        long delay = 0;
        List<Long> delays = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            delay = delay == 0 ? StressWindowRecorder.RETRY_FIRST_MS : Math.min(StressWindowRecorder.RETRY_MAX_MS, delay * 2);
            delays.add(delay);
        }
        assertThat(delays).containsExactly(500L, 1000L, 2000L, 4000L, 5000L, 5000L, 5000L, 5000L);
    }

    @Test
    void databaseDownAtClose_threeAttempts_thenTheRowsAreCountedLost_closeStaysBounded() {
        store.alwaysFail = true;
        StressWindowRecorder r = recorder(6, 60_000);
        run(r, null, 0, 12, 2, 100, 2, null);
        r.v1Observer().onEnded(BreakpointWatcher.WatchEnd.STOPPED);
        at(12);
        long started = System.nanoTime();
        r.close(clock.get());
        long closeMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        assertThat(closeMs).isLessThan(3000);
        assertThat(r.lost()).containsEntry(LossCause.WRITE_FAILED, 3L);
        assertThat(r.written()).isZero();
        assertThat(r.status()).isEqualTo(Status.INCOMPLETE);
        assertThat(store.statuses).containsExactly("RECORDING", "INCOMPLETE");
        assertThat(store.finishedLost).isEqualTo(3);
        assertThat(store.attemptsAt).hasSizeGreaterThanOrEqualTo(StressWindowRecorder.MAX_CLOSE_ATTEMPTS);
    }

    @Test
    void lostCommitConfirmation_isRetried_withoutDuplicate() {
        store.commitThenFailOnce = true;
        StressWindowRecorder r = recorder(6, 60_000);
        run(r, null, 0, 36, 2, 100, 2, null);
        r.v1Observer().onEnded(BreakpointWatcher.WatchEnd.STOPPED);
        at(36);
        r.close(clock.get());
        assertThat(store.rows).hasSize(8);
        assertThat(r.written()).isEqualTo(8);
        assertThat(r.status()).isEqualTo(Status.COMPLETE);
    }

    @Test
    void blockedDatabase_neverBlocksTheWatchNorTheSampling_fullQueueIsCountedLost() throws Exception {
        store.block = new CountDownLatch(1);
        StressWindowRecorder r = recorder(6, 60_000);
        BreakpointWatcher.Observer observer = r.v1Observer();
        // Surveillance terminee : chaque fenetre part des sa lecture.
        observer.onEnded(BreakpointWatcher.WatchEnd.STOPPED);
        V1WindowSnapshot unrelated = new V1WindowSnapshot(10_000_000, 10_000_005, 10_000_005, V1WindowSnapshot.Verdict.FALSE,
                V1WindowSnapshot.Verdict.FALSE, V1WindowSnapshot.Verdict.FALSE, 0, 0, 0, null, null, null, 100L, 25, 5, 0, 5, true, false,
                false, 100L, V1WindowSnapshot.Phase.RAMP, null);
        long worstSampleNanos = 0;
        long worstObserverNanos = 0;
        int windows = StressWindowRecorder.MAX_QUEUE + 60;
        for (int w = 0; w < windows; w++) {
            at(w * 5 + 6);
            long t0 = System.nanoTime();
            r.sample();
            worstSampleNanos = Math.max(worstSampleNanos, System.nanoTime() - t0);
            long t1 = System.nanoTime();
            observer.onJudged(unrelated);
            worstObserverNanos = Math.max(worstObserverNanos, System.nanoTime() - t1);
        }
        assertThat(TimeUnit.NANOSECONDS.toMillis(worstObserverNanos)).as("depot du recepteur V1").isLessThan(50);
        assertThat(TimeUnit.NANOSECONDS.toMillis(worstSampleNanos)).as("passage d'echantillonnage").isLessThan(200);
        assertThat(r.lost().get(LossCause.QUEUE_FULL)).isPositive();
        store.unblock();
        r.close(clock.get());
        long lost = r.lost().values().stream().mapToLong(Long::longValue).sum();
        assertThat(r.written() + lost).as("chaque fenetre ecrite ou comptee perdue").isEqualTo(windows + 1);
        assertThat(r.status()).isEqualTo(Status.INCOMPLETE);
    }

    @Test
    void close_isIdempotent() {
        StressWindowRecorder r = recorder(6, 60_000);
        run(r, null, 0, 12, 2, 100, 2, null);
        r.v1Observer().onEnded(BreakpointWatcher.WatchEnd.STOPPED);
        r.close(clock.get());
        r.close(clock.get());
        assertThat(store.statuses).containsExactly("RECORDING", "COMPLETE");
        assertThat(store.rows).hasSize(3);
    }
}

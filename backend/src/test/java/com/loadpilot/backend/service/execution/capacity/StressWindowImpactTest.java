package com.loadpilot.backend.service.execution.capacity;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.loadpilot.backend.enums.CsvDistribution;
import com.loadpilot.backend.enums.HttpMethod;
import com.loadpilot.backend.service.auth.ApplicationAuthSpec;
import com.loadpilot.backend.service.execution.BreakpointWatcher;
import com.loadpilot.backend.service.execution.HttpClientExecutionEngine;
import com.loadpilot.backend.service.execution.LiveStats;
import com.loadpilot.backend.service.execution.LoadTestSpec;
import com.loadpilot.backend.service.execution.RunningExecutionHandle;
import com.loadpilot.backend.service.execution.StepExecutionSpec;
import com.loadpilot.backend.service.execution.StepOutcome;
import com.loadpilot.backend.service.execution.StressRamp;
import com.loadpilot.backend.service.execution.StressTestSupport;
import com.loadpilot.backend.service.execution.VariableSources;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Impact de l'historique des fenetres sur le moteur (P2), contre un serveur HTTP local lance par le test (latence fixe),
 * jamais une application cible : alternance sans (A) / avec (B) historique, medianes comparees. Debit fixe (200 et 500
 * req/s, 5 paires) : operations lancees par seconde (ecart < 1 %), retard des departs, CPU du processus, memoire allouee,
 * temps en GC. Montee de stress (3 paires) : memes decisions de StressRamp (debit offert par seconde, maintien, limite).
 * Long (environ 15 min) : lance seulement avec -Dloadpilot.impact=true, poste eveille. Resultats dans
 * target/impact/stress-window-impact.txt.
 */
@EnabledIfSystemProperty(named = "loadpilot.impact", matches = "true")
class StressWindowImpactTest {

    private static final long TARGET_LATENCY_MS = 5;
    private static final int FIXED_SECONDS = 20;
    private static final int PAIRS = 5;
    private static final int STRESS_PAIRS = 3;

    private static final ExecutorService EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();
    private static HttpServer server;
    private static String baseUrl;
    private static final StringBuilder report = new StringBuilder();

    @BeforeAll
    static void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 1024);
        server.createContext("/", ex -> {
            try {
                Thread.sleep(TARGET_LATENCY_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        baseUrl = "http://localhost:" + server.getAddress().getPort();
    }

    @AfterAll
    static void stop() throws IOException {
        server.stop(0);
        EXECUTOR.shutdown();
        Path out = Path.of("target", "impact", "stress-window-impact.txt");
        Files.createDirectories(out.getParent());
        Files.writeString(out, report.toString());
    }

    private static void log(String line) {
        System.out.println(line);
        report.append(line).append(System.lineSeparator());
    }

    /** Base simulee : chaque ligne est mise en colonnes et en JSON comme par StressWindowStore, sans base. */
    private static final class SerializingStore implements StressWindowRecorder.Store {
        private final StressWindowStore columns = new StressWindowStore(null, null, new ObjectMapper());
        final AtomicLong rows = new AtomicLong();

        @Override
        public void markRecording(UUID executionId) {
        }

        @Override
        public void insert(UUID executionId, List<WindowAssembler.Row> batch) {
            for (WindowAssembler.Row row : batch) columns.columns(row);
            rows.addAndGet(batch.size());
        }

        @Override
        public void markFinished(UUID executionId, StressWindowRecorder.Status status, long written, long lost) {
        }
    }

    /** Mesures d'un essai. */
    record Run(boolean recorded, double launchedPerSecond, Long wakeLagP95Us, long wakeLagMaxUs, long lateTakes, double cpuSeconds,
            long allocatedMb, long gcMs, int gcCount, List<Double> offeredPerSecond, StressRamp.Limit limit, long windows) {
    }

    private static Run run(boolean recorded, LoadTestSpec spec, int steadyFrom, int steadyTo) {
        RunningExecutionHandle handle = new RunningExecutionHandle();
        SerializingStore store = new SerializingStore();
        StressWindowRecorder recorder = recorded ? StressWindowRecorder.start(UUID.randomUUID(), handle, store) : null;
        BreakpointWatcher.Session watcher = spec.stress() == null ? null : BreakpointWatcher.start(handle, decision -> {
            handle.stressOutcome(decision);
            handle.requestStop();
        }, recorder == null ? null : recorder.v1Observer());
        List<StepExecutionSpec> steps = List.of(new StepExecutionSpec(UUID.randomUUID(), "etape", HttpMethod.GET, "/x",
                null, null, null, null, null, null, null, null, null));

        com.sun.management.OperatingSystemMXBean os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long cpu0 = os.getProcessCpuTime();
        long alloc0 = threads.getTotalThreadAllocatedBytes();
        long[] gc0 = gc();
        new HttpClientExecutionEngine(5, new ObjectMapper(), EXECUTOR).execute(steps, baseUrl, ApplicationAuthSpec.none(), spec, handle,
                new VariableSources(List.of(), CsvDistribution.PER_VIRTUAL_USER, Map.of(), steps));
        long engineEnd = System.nanoTime();
        if (watcher != null) watcher.stop();
        if (recorder != null) recorder.close(engineEnd);
        long cpu1 = os.getProcessCpuTime();
        long alloc1 = threads.getTotalThreadAllocatedBytes();
        long[] gc1 = gc();

        LiveStats live = handle.liveStats();
        LiveStats.Measures steady = live.window(steadyFrom, steadyTo).measures();
        List<Double> offered = new ArrayList<>();
        long endSecond = (engineEnd - live.startedNanos()) / 1_000_000_000L;
        for (long s = 0; s < endSecond; s++) {
            LiveStats.LoadLevel level = live.loadLevelAt(s);
            offered.add(level == null ? null : level.offeredRps());
        }
        if (recorder != null) {
            assertThat(recorder.status()).as("historique complet").isEqualTo(StressWindowRecorder.Status.COMPLETE);
        }
        return new Run(recorded, steady.launched() / (double) (steadyTo - steadyFrom), steady.pace().wakeLagP95Micros(),
                steady.pace().wakeLagMaxMicros(), steady.pace().lateTakes(), (cpu1 - cpu0) / 1e9, (alloc1 - alloc0) / (1024 * 1024),
                gc1[0] - gc0[0], (int) (gc1[1] - gc0[1]), offered, handle.stressRamp() == null ? null : handle.stressRamp().limitReached(),
                store.rows.get());
    }

    private static long[] gc() {
        long time = 0;
        long count = 0;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            time += Math.max(0, gc.getCollectionTime());
            count += Math.max(0, gc.getCollectionCount());
        }
        return new long[] {time, count};
    }

    private static double median(List<Double> values) {
        double[] v = values.stream().mapToDouble(Double::doubleValue).sorted().toArray();
        return v.length % 2 == 1 ? v[v.length / 2] : (v[v.length / 2 - 1] + v[v.length / 2]) / 2;
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.2f", v);
    }

    private static void summarize(String label, List<Run> a, List<Run> b) {
        log("== " + label + " ==");
        for (int i = 0; i < a.size(); i++) {
            log("paire " + (i + 1) + " : A " + line(a.get(i)) + " | B " + line(b.get(i)));
        }
        double la = median(a.stream().map(Run::launchedPerSecond).toList());
        double lb = median(b.stream().map(Run::launchedPerSecond).toList());
        log("medianes lancees/s : A " + fmt(la) + " B " + fmt(lb) + " ecart " + fmt((lb - la) / la * 100) + " %");
        log("medianes retard reveil P95 (us) : A " + fmt(median(a.stream().map(r -> r.wakeLagP95Us() == null ? 0.0 : r.wakeLagP95Us()).toList()))
                + " B " + fmt(median(b.stream().map(r -> r.wakeLagP95Us() == null ? 0.0 : r.wakeLagP95Us()).toList())));
        log("medianes retard reveil max (us) : A " + fmt(median(a.stream().map(r -> (double) r.wakeLagMaxUs()).toList()))
                + " B " + fmt(median(b.stream().map(r -> (double) r.wakeLagMaxUs()).toList())));
        log("medianes departs en retard : A " + fmt(median(a.stream().map(r -> (double) r.lateTakes()).toList()))
                + " B " + fmt(median(b.stream().map(r -> (double) r.lateTakes()).toList())));
        log("medianes CPU processus (s) : A " + fmt(median(a.stream().map(Run::cpuSeconds).toList()))
                + " B " + fmt(median(b.stream().map(Run::cpuSeconds).toList())));
        log("medianes memoire allouee (Mo) : A " + fmt(median(a.stream().map(r -> (double) r.allocatedMb()).toList()))
                + " B " + fmt(median(b.stream().map(r -> (double) r.allocatedMb()).toList())));
        log("medianes GC (ms / collectes) : A " + fmt(median(a.stream().map(r -> (double) r.gcMs()).toList())) + " / "
                + fmt(median(a.stream().map(r -> (double) r.gcCount()).toList())) + " B "
                + fmt(median(b.stream().map(r -> (double) r.gcMs()).toList())) + " / "
                + fmt(median(b.stream().map(r -> (double) r.gcCount()).toList())));
    }

    private static String line(Run r) {
        return fmt(r.launchedPerSecond()) + " lancees/s, reveil P95 " + r.wakeLagP95Us() + " us max " + r.wakeLagMaxUs() + " us, "
                + r.lateTakes() + " en retard, CPU " + fmt(r.cpuSeconds()) + " s, " + r.allocatedMb() + " Mo, GC " + r.gcMs() + " ms/"
                + r.gcCount() + (r.recorded() ? ", " + r.windows() + " fenetres" : "");
    }

    @Test
    void fixedRate_200_and_500_rps_launchedPerSecondWithinOnePercent() {
        log("Impact de l'historique des fenetres - " + Instant.now() + " - serveur local, latence " + TARGET_LATENCY_MS + " ms, "
                + Runtime.getRuntime().availableProcessors() + " coeurs");
        // Chauffe (JIT), ecartee.
        run(false, fixed(200, 10), 2, 9);
        run(true, fixed(200, 10), 2, 9);
        for (int rps : new int[] {200, 500}) {
            List<Run> a = new ArrayList<>();
            List<Run> b = new ArrayList<>();
            for (int i = 0; i < PAIRS; i++) {
                a.add(run(false, fixed(rps, FIXED_SECONDS), 2, FIXED_SECONDS - 1));
                b.add(run(true, fixed(rps, FIXED_SECONDS), 2, FIXED_SECONDS - 1));
            }
            summarize("debit fixe " + rps + " req/s, " + FIXED_SECONDS + " s, A sans historique / B avec", a, b);
            double la = median(a.stream().map(Run::launchedPerSecond).toList());
            double lb = median(b.stream().map(Run::launchedPerSecond).toList());
            assertThat(Math.abs(lb - la) / la * 100).as("ecart des lancees/s a %d req/s", rps).isLessThan(1.0);
        }
    }

    @Test
    void stressRamp_sameRampDecisions_withAndWithoutHistory() {
        // Montee de 20 req/s par seconde jusqu'a 200 req/s (vers 50 s), maintien 30 s : fin par la limite TARGET_RPS.
        LoadTestSpec spec = LoadTestSpec.stress(new StressRamp.Limits(400, 200, 120, 20), 0);
        List<Run> a = new ArrayList<>();
        List<Run> b = new ArrayList<>();
        for (int i = 0; i < STRESS_PAIRS; i++) {
            a.add(run(false, spec, 55, 75));
            b.add(run(true, spec, 55, 75));
        }
        summarize("montee de stress jusqu'a 200 req/s, A sans historique / B avec (mesures sur [55, 75[ s)", a, b);
        Run reference = a.get(0);
        for (Run r : concat(a, b)) {
            assertThat(r.limit()).isEqualTo(StressRamp.Limit.TARGET_RPS);
            int common = Math.min(r.offeredPerSecond().size(), reference.offeredPerSecond().size()) - 1;
            assertThat(r.offeredPerSecond().subList(0, common)).as("debit offert seconde par seconde")
                    .isEqualTo(reference.offeredPerSecond().subList(0, common));
        }
        log("decisions de StressRamp : debit offert identique seconde par seconde sur les " + (STRESS_PAIRS * 2) + " essais, fin "
                + reference.limit() + " ; duree (s) A " + a.stream().map(r -> r.offeredPerSecond().size()).toList() + " B "
                + b.stream().map(r -> r.offeredPerSecond().size()).toList());
    }

    @Test
    void windowRead_lockHoldTime_andAllocation_onAFullRing() {
        AtomicLong clock = new AtomicLong(1_000_000_000L);
        RunningExecutionHandle handle = new RunningExecutionHandle();
        LiveStats live = StressTestSupport.liveStats(handle, clock::get);
        // 300 s a 500 req/s : anneau plein, histogrammes alloues.
        for (long s = 0; s < 300; s++) {
            clock.set(1_000_000_000L + TimeUnit.SECONDS.toNanos(s));
            live.recordLoadLevel(500);
            for (int i = 0; i < 500; i++) {
                live.requestLaunched();
                live.record(-1, new StepOutcome(null, 200, 5 + (i % 50), true, null, Instant.now()));
            }
        }
        com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        StressWindowStore columns = new StressWindowStore(null, null, new ObjectMapper());
        Instant anchor = Instant.now();
        for (int i = 0; i < 2000; i++) WindowMetrics.read(live, null, null, 0, 290, 295, clock.get(), false, anchor, 299);
        int n = 5000;
        long[] windowCall = new long[n];
        long[] fullRead = new long[n];
        long alloc0 = threads.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < n; i++) {
            long t0 = System.nanoTime();
            live.window(290, 295);
            windowCall[i] = System.nanoTime() - t0;
        }
        long allocWindow = (threads.getCurrentThreadAllocatedBytes() - alloc0) / n;
        long alloc1 = threads.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < n; i++) {
            long t0 = System.nanoTime();
            WindowMetrics m = WindowMetrics.read(live, null, null, 58, 290, 295, clock.get(), false, anchor, 299);
            fullRead[i] = System.nanoTime() - t0;
            if (m.windowIndex() < 0) throw new IllegalStateException();
        }
        long allocRead = (threads.getCurrentThreadAllocatedBytes() - alloc1) / n;
        WindowAssembler.Row row = new WindowAssembler.Row(WindowMetrics.read(live, null, null, 58, 290, 295, clock.get(), false, anchor, 299),
                WindowAssembler.V1Status.NOT_JUDGED, WindowAssembler.V1NotJudged.WATCH_ENDED, null, null);
        long alloc2 = threads.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < n; i++) columns.columns(row);
        long allocColumns = (threads.getCurrentThreadAllocatedBytes() - alloc2) / n;
        Arrays.sort(windowCall);
        Arrays.sort(fullRead);
        log("== lecture d'une fenetre sur un anneau plein (300 s a 500 req/s), fil de plateforme ==");
        log("LiveStats.window(5 s) [deux prises du verrou, borne haute] : mediane " + windowCall[n / 2] / 1000 + " us, P99 "
                + windowCall[n * 99 / 100] / 1000 + " us, max " + windowCall[n - 1] / 1000 + " us, " + allocWindow + " octets alloues");
        log("lecture complete d'une fenetre (WindowMetrics.read : 6 lectures, 12 prises du verrou) : mediane " + fullRead[n / 2] / 1000
                + " us, P99 " + fullRead[n * 99 / 100] / 1000 + " us, max " + fullRead[n - 1] / 1000 + " us, " + allocRead
                + " octets alloues");
        log("mise en colonnes et JSON d'une ligne : " + allocColumns + " octets alloues");
        assertThat(windowCall[n / 2]).isLessThan(TimeUnit.MILLISECONDS.toNanos(1));
    }

    private static LoadTestSpec fixed(int rps, int seconds) {
        return new LoadTestSpec(100, 0, seconds, null, 0, rps);
    }

    private static List<Run> concat(List<Run> a, List<Run> b) {
        List<Run> all = new ArrayList<>(a);
        all.addAll(b);
        return all;
    }
}

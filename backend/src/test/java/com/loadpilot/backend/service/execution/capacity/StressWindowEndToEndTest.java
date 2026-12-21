package com.loadpilot.backend.service.execution.capacity;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.loadpilot.backend.enums.CsvDistribution;
import com.loadpilot.backend.enums.HttpMethod;
import com.loadpilot.backend.service.auth.ApplicationAuthSpec;
import com.loadpilot.backend.service.execution.BreakpointDetector;
import com.loadpilot.backend.service.execution.BreakpointWatcher;
import com.loadpilot.backend.service.execution.HttpClientExecutionEngine;
import com.loadpilot.backend.service.execution.LoadTestSpec;
import com.loadpilot.backend.service.execution.RunningExecutionHandle;
import com.loadpilot.backend.service.execution.StepExecutionSpec;
import com.loadpilot.backend.service.execution.StressRamp;
import com.loadpilot.backend.service.execution.V1WindowSnapshot;
import com.loadpilot.backend.service.execution.VariableSources;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Chaine complete avec l'historique des fenetres (environ une minute), contre un serveur HTTP local lance par le test :
 * la rupture est decidee comme sans historique, et l'historique ecrit en garde la trace exacte (photographie V1 de la
 * fenetre du debut de l'anomalie egale a la rupture decidee), sans fenetre manquante jusqu'a la derniere, partielle.
 */
class StressWindowEndToEndTest {

    private static final int CAPACITY_RPS = 6;
    private static final long SLOW_MS = 800;

    private static final ExecutorService EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();
    private static final Deque<Long> arrivals = new ArrayDeque<>();
    private static HttpServer server;
    private static String baseUrl;

    @BeforeAll
    static void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", ex -> {
            boolean overloaded;
            synchronized (arrivals) {
                long now = System.nanoTime();
                arrivals.addLast(now);
                while (!arrivals.isEmpty() && arrivals.peekFirst() < now - 1_000_000_000L) arrivals.removeFirst();
                overloaded = arrivals.size() > CAPACITY_RPS;
            }
            if (overloaded) {
                try {
                    Thread.sleep(SLOW_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        baseUrl = "http://localhost:" + server.getAddress().getPort();
    }

    @AfterAll
    static void stop() {
        server.stop(0);
        EXECUTOR.shutdown();
    }

    @Test
    void rupture_isRecordedExactlyAsDecided_everyWindowWritten_lastOnePartial() {
        RunningExecutionHandle handle = new RunningExecutionHandle();
        StressWindowRecorderTest.MemoryStore store = new StressWindowRecorderTest.MemoryStore();
        StressWindowRecorder recorder = StressWindowRecorder.start(UUID.randomUUID(), handle, store);
        // Comme ExecutionServiceImpl : la rupture confirmee est gardee et arrete le test.
        BreakpointWatcher.Session watcher = BreakpointWatcher.start(handle, decision -> {
            handle.stressOutcome(decision);
            handle.requestStop();
        }, recorder.v1Observer());
        List<StepExecutionSpec> steps = List.of(new StepExecutionSpec(UUID.randomUUID(), "etape", HttpMethod.GET, "/x",
                null, null, null, null, null, null, null, null, null));
        new HttpClientExecutionEngine(5, new ObjectMapper(), EXECUTOR).execute(steps, baseUrl, ApplicationAuthSpec.none(),
                LoadTestSpec.stress(new StressRamp.Limits(200, 500, 150), 0), handle,
                new VariableSources(List.of(), CsvDistribution.PER_VIRTUAL_USER, Map.of(), steps));
        long engineEnd = System.nanoTime();
        watcher.stop();
        recorder.close(engineEnd);

        assertThat(handle.stressOutcome()).isInstanceOf(BreakpointWatcher.Ruptured.class);
        BreakpointDetector.Breakpoint breakpoint = ((BreakpointWatcher.Ruptured) handle.stressOutcome()).breakpoint();

        assertThat(recorder.status()).isEqualTo(StressWindowRecorder.Status.COMPLETE);
        assertThat(recorder.lost()).isEmpty();
        List<Integer> indexes = new ArrayList<>(store.rows.keySet());
        int last = indexes.get(indexes.size() - 1);
        assertThat(indexes).as("aucune fenetre manquante").hasSize(last + 1);
        assertThat(recorder.written()).isEqualTo(last + 1);
        long engineSeconds = (engineEnd - handle.liveStats().startedNanos()) / 1_000_000_000L;
        assertThat(store.rows.get(last).metrics().endSecond()).as("derniere fenetre jusqu'a la fin du moteur").isGreaterThan(engineSeconds);

        // Fenetre du debut de l'anomalie : la photographie dit exactement ce que la decision a retenu.
        int onsetIndex = (int) (breakpoint.onsetSecond() / 5);
        WindowAssembler.Row onset = store.rows.get(onsetIndex);
        assertThat(onset.v1Status()).isEqualTo(WindowAssembler.V1Status.JUDGED);
        for (BreakpointDetector.Criterion c : breakpoint.criteria()) {
            assertThat(onset.v1().verdict(c)).as("critere %s au debut de l'anomalie", c).isEqualTo(V1WindowSnapshot.Verdict.TRUE);
        }
        assertThat(onset.v1().p95Ms()).isEqualTo(breakpoint.p95Ms());
        assertThat(onset.v1().offeredRps()).isEqualTo(breakpoint.windowOfferedRps());
        assertThat(onset.v1().throughputRps()).isEqualTo(breakpoint.throughputRps());
        assertThat(onset.v1().baselineP95Ms()).isEqualTo(breakpoint.baselineP95Ms());
        // Serie confirmee sur 3 fenetres : la fenetre de confirmation porte une serie de 3 pour au moins un critere confirme.
        WindowAssembler.Row confirmation = store.rows.get((int) (breakpoint.confirmedSecond() / 5) - 1);
        assertThat(breakpoint.criteria()).anySatisfy(c -> assertThat(switch (c) {
            case RESPONSE_TIME -> confirmation.v1().responseTimeStreak();
            case REFUSALS -> confirmation.v1().refusalsStreak();
            case THROUGHPUT -> confirmation.v1().throughputStreak();
        }).isEqualTo(3));
        // Apres la decision, plus aucun jugement : fenetres non jugees, jamais reevaluees.
        for (int i = (int) (breakpoint.confirmedSecond() / 5); i <= last; i++) {
            assertThat(store.rows.get(i).v1Status()).as("fenetre %d", i).isEqualTo(WindowAssembler.V1Status.NOT_JUDGED);
        }
        for (int i = 0; i < 8; i++) assertThat(store.rows.get(i).v1NotJudged()).isEqualTo(WindowAssembler.V1NotJudged.BEFORE_BASELINE_END);
        // Toutes les operations lancees pendant le test sont dans l'historique.
        long launched = store.rows.values().stream().mapToLong(r -> r.metrics().window().measures().launched()).sum();
        assertThat(launched).isEqualTo(handle.liveStats().window(0, engineSeconds + 1).measures().launched());
    }
}

package com.loadpilot.backend.service.execution.capacity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.loadpilot.backend.entity.Execution;
import com.loadpilot.backend.enums.ExecutionStatus;
import com.loadpilot.backend.repository.ExecutionRepository;
import com.loadpilot.backend.repository.ScenarioRepository;
import com.loadpilot.backend.service.execution.BreakpointWatcher;
import com.loadpilot.backend.service.execution.LiveStats;
import com.loadpilot.backend.service.execution.RunningExecutionHandle;
import com.loadpilot.backend.service.execution.StressTestSupport;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * Historique des fenetres en base (migration 052, H2) : ecriture par lots sans doublon, contraintes, statut sur
 * l'execution, lecture par l'API, suppression avec l'execution.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class StressWindowStoreIntegrationTest {

    private static final RequestPostProcessor AS_SUPER_ADMIN = jwt().authorities(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"));
    private static final RequestPostProcessor AS_VIEWER = jwt().authorities(new SimpleGrantedAuthority("ROLE_VIEWER"));
    private static final long START = 1_000_000_000L;

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private ScenarioRepository scenarioRepository;
    @Autowired private ExecutionRepository executionRepository;
    @Autowired private StressWindowStore store;
    @Autowired private JdbcTemplate jdbc;

    @MockBean private JwtDecoder jwtDecoder;

    private JsonNode postJson(String url, Object body) throws Exception {
        String response = mockMvc.perform(post(url).with(AS_SUPER_ADMIN).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body))).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return objectMapper.readTree(response);
    }

    private String[] appAndScenario() throws Exception {
        String appId = postJson("/api/applications", Map.of("name", "stress-windows-" + UUID.randomUUID(),
                "url", "http://example.com/" + UUID.randomUUID())).get("id").asText();
        String scenarioId = postJson("/api/scenarios", Map.of("applicationId", appId, "name", "s")).get("id").asText();
        return new String[] {appId, scenarioId};
    }

    private UUID execution(String scenarioId, ExecutionStatus status) {
        var scenario = scenarioRepository.findById(UUID.fromString(scenarioId)).orElseThrow();
        return executionRepository.saveAndFlush(Execution.builder().scenario(scenario).startedAt(Instant.now()).status(status)
                .totalSteps(0).successfulSteps(0).failedSteps(0).build()).getId();
    }

    /** Base reelle, lots gardes pour les reecrire. */
    private final class KeepingStore implements StressWindowRecorder.Store {
        final List<WindowAssembler.Row> rows = new CopyOnWriteArrayList<>();

        @Override
        public void markRecording(UUID executionId) {
            store.markRecording(executionId);
        }

        @Override
        public void insert(UUID executionId, List<WindowAssembler.Row> batch) {
            store.insert(executionId, batch);
            rows.addAll(batch);
        }

        @Override
        public void markFinished(UUID executionId, StressWindowRecorder.Status status, long written, long lost) {
            store.markFinished(executionId, status, written, lost);
        }
    }

    /** Test de stress simule de 52 s (11 fenetres, la derniere partielle de 1 400 ms), surveillance V1 comprise. */
    private KeepingStore record(UUID executionId) {
        return record(executionId, 51_400);
    }

    /** Idem, moteur arrete a "engineEndMs" (derniere fenetre partielle, a partir de 50 s). */
    private KeepingStore record(UUID executionId, long engineEndMs) {
        AtomicLong clock = new AtomicLong(START);
        RunningExecutionHandle handle = new RunningExecutionHandle();
        LiveStats live = StressTestSupport.liveStats(handle, clock::get);
        StressTestSupport.ramp(handle, live, clock::get, 200, 500);
        KeepingStore keeping = new KeepingStore();
        StressWindowRecorder recorder = StressWindowRecorder.start(executionId, handle, keeping, 6, 60_000, clock::get,
                () -> Instant.parse("2026-12-19T10:00:00Z").toEpochMilli(), false);
        Supplier<BreakpointWatcher.Outcome> watcher = StressTestSupport.watcher(handle, recorder.v1Observer());
        for (long s = 0; s < 52; s++) {
            if (s >= 2) StressTestSupport.traffic(live, clock, START, s, s + 1, s < 40 ? 2 : 5, 100, s < 40 ? 2 : 5);
            else clock.set(START + TimeUnit.SECONDS.toNanos(s));
            watcher.get();
            recorder.sample();
        }
        recorder.v1Observer().onEnded(BreakpointWatcher.WatchEnd.STOPPED);
        clock.set(START + TimeUnit.MILLISECONDS.toNanos(engineEndMs));
        recorder.close(clock.get());
        assertThat(recorder.status()).isEqualTo(StressWindowRecorder.Status.COMPLETE);
        return keeping;
    }

    private JsonNode history(UUID executionId) throws Exception {
        String body = mockMvc.perform(get("/api/executions/" + executionId + "/stress-windows").with(AS_VIEWER))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return objectMapper.readTree(body);
    }

    private int rows(UUID executionId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM stress_window WHERE execution_id = ?", Integer.class, executionId);
    }

    @Test
    void recordedHistory_isReadBack_withExplicitNulls_v1Part_andCompleteStatus() throws Exception {
        UUID id = execution(appAndScenario()[1], ExecutionStatus.SUCCESS);
        record(id);

        JsonNode h = history(id);
        assertThat(h.get("available").asBoolean()).isTrue();
        assertThat(h.get("status").asText()).isEqualTo("COMPLETE");
        assertThat(h.get("complete").asBoolean()).isTrue();
        assertThat(h.get("windowsWritten").asLong()).isEqualTo(11);
        assertThat(h.get("windowsLost").asLong()).isZero();
        assertThat(h.get("missingWindowIndexes")).isEmpty();
        JsonNode windows = h.get("windows");
        assertThat(windows).hasSize(11);

        JsonNode w0 = windows.get(0);
        assertThat(w0.get("startedAt").asText()).isEqualTo("2026-12-19T10:00:00Z");
        assertThat(w0.at("/operations/launchedCount").asLong()).isEqualTo(6);
        assertThat(w0.at("/latency/latencySamples").asLong()).isEqualTo(6);
        assertThat(w0.at("/load/inFlightMax").asLong()).as("une operation en cours a la fois").isEqualTo(1);
        assertThat(w0.at("/injector/readings").asInt()).isZero();
        assertThat(w0.at("/injector/cpuMaxPct").isNull()).as("aucune lecture : null, pas 0").isTrue();
        assertThat(w0.at("/failuresByKind/HTTP_5XX_count").asLong()).isZero();
        assertThat(w0.at("/auxiliaryByKind/CSRF_TOKEN/launched_count").asLong()).isZero();
        assertThat(w0.at("/perSecond")).hasSize(5);
        assertThat(w0.at("/perSecond/0/launched_count").asLong()).as("seconde 0 sans trafic").isZero();
        assertThat(w0.at("/perSecond/2/launched_count").asLong()).isEqualTo(2);
        assertThat(w0.at("/v1/status").asText()).isEqualTo("NOT_JUDGED");
        assertThat(w0.at("/v1/notJudgedReason").asText()).isEqualTo("BEFORE_BASELINE_END");
        assertThat(w0.at("/v1/phase").asText()).isEqualTo("WARMUP");
        assertThat(w0.at("/v1/responseTime").isNull()).isTrue();

        JsonNode w8 = windows.get(8);
        assertThat(w8.at("/v1/status").asText()).isEqualTo("JUDGED");
        assertThat(w8.at("/v1/responseTime/verdict").asText()).isEqualTo("FALSE");
        assertThat(w8.at("/v1/responseTime/streak").asInt()).isZero();
        assertThat(w8.at("/v1/throughput/verdict").asText()).isEqualTo("FALSE");
        assertThat(w8.at("/v1/completedCount").asLong()).isEqualTo(25);
        assertThat(w8.at("/v1/judgedAtSecond").asLong()).isEqualTo(45);
        assertThat(w8.at("/v1/phase").asText()).isEqualTo("RAMP");
        assertThat(w8.at("/v1Counters/throughputRps").asDouble()).isEqualTo(5.0);

        assertThat(w8.at("/operations/launchedRps").asDouble()).isEqualTo(5.0);
        assertThat(w8.at("/operations/resultsRps").asDouble()).isEqualTo(5.0);

        JsonNode last = windows.get(10);
        assertThat(last.get("partial").asBoolean()).isTrue();
        assertThat(last.get("durationMs").asLong()).isEqualTo(1400);
        assertThat(last.at("/v1/notJudgedReason").asText()).isEqualTo("PARTIAL_WINDOW");
        // 1 400 ms : debits sur la duree reelle (secondes 50 et 51, 5 operations chacune).
        assertThat(last.at("/operations/launchedCount").asLong()).isEqualTo(10);
        assertThat(last.at("/operations/launchedRps").asDouble()).isEqualTo(10 * 1000.0 / 1400);
        assertThat(last.at("/operations/resultsRps").asDouble()).isEqualTo(10 * 1000.0 / 1400);
        assertThat(last.at("/v1Counters/throughputRps").asDouble()).isEqualTo(10 * 1000.0 / 1400);
    }

    @Test
    void partialWindowUnderOneSecond_ratesAreNull_inTheDatabaseAndInTheJson_durationAndCountsKept() throws Exception {
        UUID id = execution(appAndScenario()[1], ExecutionStatus.SUCCESS);
        record(id, 50_400);

        Map<String, Object> row = jdbc.queryForMap("SELECT duration_ms, partial, started_at, ended_at, launched_count, results_count, "
                + "completed_count, launched_rps, results_rps, throughput_rps FROM stress_window WHERE execution_id = ? AND window_index = 10", id);
        assertThat(row.get("launched_rps")).isNull();
        assertThat(row.get("results_rps")).isNull();
        assertThat(row.get("throughput_rps")).isNull();
        assertThat(((Number) row.get("duration_ms")).longValue()).isEqualTo(400);
        assertThat(row.get("partial")).isEqualTo(true);
        assertThat(((Number) row.get("launched_count")).longValue()).isEqualTo(5);
        assertThat(((Number) row.get("results_count")).longValue()).isEqualTo(5);
        assertThat(((Number) row.get("completed_count")).longValue()).isEqualTo(5);

        JsonNode h = history(id);
        assertThat(h.get("complete").asBoolean()).isTrue();
        JsonNode last = h.get("windows").get(10);
        assertThat(last.get("durationMs").asLong()).isEqualTo(400);
        assertThat(last.get("partial").asBoolean()).isTrue();
        assertThat(Instant.parse(last.get("startedAt").asText())).isEqualTo(Instant.parse("2026-12-19T10:00:50Z"));
        assertThat(Instant.parse(last.get("endedAt").asText())).isEqualTo(Instant.parse("2026-12-19T10:00:50.400Z"));
        assertThat(last.at("/operations/launchedCount").asLong()).isEqualTo(5);
        assertThat(last.at("/operations/resultsCount").asLong()).isEqualTo(5);
        assertThat(last.at("/v1Counters/completedCount").asLong()).isEqualTo(5);
        // Cle presente, valeur null explicite (jamais absente, jamais 0).
        assertThat(last.get("operations").has("launchedRps")).isTrue();
        assertThat(last.at("/operations/launchedRps").isNull()).isTrue();
        assertThat(last.get("operations").has("resultsRps")).isTrue();
        assertThat(last.at("/operations/resultsRps").isNull()).isTrue();
        assertThat(last.get("v1Counters").has("throughputRps")).isTrue();
        assertThat(last.at("/v1Counters/throughputRps").isNull()).isTrue();
        // Fenetres completes : debits presents.
        assertThat(h.get("windows").get(9).at("/operations/launchedRps").asDouble()).isEqualTo(5.0);
    }

    @Test
    void rewritingABatchAlreadyCommitted_createsNoDuplicate_andTheConstraintsHold() throws Exception {
        UUID id = execution(appAndScenario()[1], ExecutionStatus.SUCCESS);
        KeepingStore keeping = record(id);
        assertThat(rows(id)).isEqualTo(11);

        // Confirmation de validation perdue : le meme lot est reecrit, rien n'est double.
        store.insert(id, keeping.rows);
        store.insert(id, keeping.rows.subList(0, 3));
        assertThat(rows(id)).isEqualTo(11);

        String insert = "INSERT INTO stress_window (id, execution_id, window_index, start_second, end_second, duration_ms, partial, "
                + "started_at, ended_at, read_at_second, measures_version, load_levels_noted, virtual_users_started_count, launched_count, "
                + "throttle_replays_count, retries_count, successes_count, failures_count, results_count, launched_rps, results_rps, "
                + "http_responses_count, not_received_count, indeterminate_count, completed_count, throughput_rps, responses_count, "
                + "timeouts_count, connections_refused_count, too_many_requests_count, unavailable_count, latency_samples, "
                + "auxiliary_launched_count, auxiliary_completed_count, pace_wakeups_count, pace_wake_lag_max_us, pace_late_takes_count, "
                + "pace_late_take_max_us, injector_readings, failures_json, auxiliary_json, per_second_json, v1_status) "
                + "VALUES (?, ?, ?, ?, ?, 5000, false, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, "
                + "0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, '{}', '{}', '[]', 'NOT_JUDGED')";
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), id, 3, 15, 20)).as("unicite (execution, fenetre)")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), id, -1, 0, 5)).as("window_index >= 0")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), id, 50, 250, 250)).as("end_second > start_second")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), UUID.randomUUID(), 0, 0, 5)).as("execution existante")
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void missingWindow_orInterruptedRecording_isNeverPresentedAsComplete() throws Exception {
        UUID id = execution(appAndScenario()[1], ExecutionStatus.SUCCESS);
        record(id);
        jdbc.update("DELETE FROM stress_window WHERE execution_id = ? AND window_index = 4", id);
        JsonNode h = history(id);
        assertThat(h.get("complete").asBoolean()).isFalse();
        assertThat(h.get("missingWindowIndexes")).extracting(JsonNode::asInt).containsExactly(4);

        // Redemarrage pendant le test : statut reste RECORDING sur une execution terminee.
        UUID interrupted = execution(appAndScenario()[1], ExecutionStatus.FAILED);
        store.markRecording(interrupted);
        JsonNode i = history(interrupted);
        assertThat(i.get("available").asBoolean()).isTrue();
        assertThat(i.get("status").asText()).isEqualTo("INTERRUPTED");
        assertThat(i.get("complete").asBoolean()).isFalse();

        UUID running = execution(appAndScenario()[1], ExecutionStatus.RUNNING);
        store.markRecording(running);
        assertThat(history(running).get("status").asText()).isEqualTo("RECORDING");
    }

    @Test
    void executionWithoutHistory_isNotAnError_unknownExecutionIs404() throws Exception {
        UUID manual = execution(appAndScenario()[1], ExecutionStatus.SUCCESS);
        JsonNode h = history(manual);
        assertThat(h.get("available").asBoolean()).isFalse();
        assertThat(h.get("status").isNull()).isTrue();
        assertThat(h.get("windows")).isEmpty();

        mockMvc.perform(get("/api/executions/" + UUID.randomUUID() + "/stress-windows").with(AS_VIEWER))
                .andExpect(status().isNotFound());
    }

    @Test
    void windowsAreDeletedWithTheirExecution_orTheirApplication_andByCascade() throws Exception {
        UUID deleted = execution(appAndScenario()[1], ExecutionStatus.SUCCESS);
        record(deleted);
        mockMvc.perform(delete("/api/executions/" + deleted).with(AS_SUPER_ADMIN)).andExpect(status().isNoContent());
        assertThat(rows(deleted)).isZero();

        String[] app = appAndScenario();
        UUID viaApplication = execution(app[1], ExecutionStatus.SUCCESS);
        record(viaApplication);
        mockMvc.perform(delete("/api/applications/" + app[0]).with(AS_SUPER_ADMIN)).andExpect(status().isNoContent());
        assertThat(rows(viaApplication)).isZero();

        UUID cascaded = execution(appAndScenario()[1], ExecutionStatus.SUCCESS);
        record(cascaded);
        jdbc.update("DELETE FROM execution WHERE id = ?", cascaded);
        assertThat(rows(cascaded)).as("ON DELETE CASCADE").isZero();
    }

    @Test
    void executionSaves_neverOverwriteTheHistoryStatus() {
        UUID id;
        try {
            id = execution(appAndScenario()[1], ExecutionStatus.RUNNING);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        Execution loaded = executionRepository.findById(id).orElseThrow();
        store.markFinished(id, StressWindowRecorder.Status.COMPLETE, 7, 0);
        // Sauvegarde d'une entite chargee avant l'ecriture du statut (annulation, finalisation...).
        loaded.setStatus(ExecutionStatus.SUCCESS);
        executionRepository.saveAndFlush(loaded);
        Map<String, Object> row = jdbc.queryForMap("SELECT stress_window_status, stress_windows_written FROM execution WHERE id = ?", id);
        assertThat(row.get("stress_window_status")).isEqualTo("COMPLETE");
        assertThat(((Number) row.get("stress_windows_written")).longValue()).isEqualTo(7);
    }
}

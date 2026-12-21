package com.loadpilot.backend.service.execution.capacity;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.loadpilot.backend.dto.response.StressWindowHistoryResponse;
import com.loadpilot.backend.dto.response.StressWindowResponse;
import com.loadpilot.backend.enums.ExecutionStatus;
import com.loadpilot.backend.exception.ResourceNotFoundException;
import com.loadpilot.backend.service.execution.AuxiliaryKind;
import com.loadpilot.backend.service.execution.FailureKind;
import com.loadpilot.backend.service.execution.LiveStats;
import com.loadpilot.backend.service.execution.V1WindowSnapshot;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Historique des fenetres en base (table stress_window, colonnes stress_window_status / stress_windows_written /
 * stress_windows_lost de l'execution) : ecriture JDBC par lots, une transaction par lot, lignes deja presentes sautees ;
 * lecture pour l'API. Les colonnes de l'execution ne sont ecrites qu'ici, en SQL : elles ne sont pas mappees sur
 * l'entite Execution, dont chaque sauvegarde reecrit toutes les colonnes et pourrait les remettre a une valeur perimee.
 */
@Component
@RequiredArgsConstructor
public class StressWindowStore implements StressWindowRecorder.Store {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ObjectMapper objectMapper;

    @Override
    public void markRecording(UUID executionId) {
        jdbc.update("UPDATE execution SET stress_window_status = ?, stress_windows_written = 0, stress_windows_lost = 0 WHERE id = ?",
                StressWindowRecorder.Status.RECORDING.name(), executionId);
    }

    @Override
    public void markFinished(UUID executionId, StressWindowRecorder.Status status, long written, long lost) {
        jdbc.update("UPDATE execution SET stress_window_status = ?, stress_windows_written = ?, stress_windows_lost = ? WHERE id = ?",
                status.name(), written, lost, executionId);
    }

    @Override
    public void insert(UUID executionId, List<WindowAssembler.Row> rows) {
        if (rows.isEmpty()) return;
        List<Map<String, Object>> columns = new ArrayList<>(rows.size());
        for (WindowAssembler.Row row : rows) columns.add(columns(row));
        transactions.executeWithoutResult(status -> {
            // Lot deja valide, confirmation perdue : lignes presentes sautees, sans doublon.
            Set<Integer> present = new HashSet<>(jdbc.queryForList(
                    "SELECT window_index FROM stress_window WHERE execution_id = ?", Integer.class, executionId));
            List<Object[]> args = new ArrayList<>();
            List<String> names = new ArrayList<>(columns.get(0).keySet());
            for (Map<String, Object> c : columns) {
                if (present.contains((Integer) c.get("window_index"))) continue;
                Object[] values = new Object[names.size() + 2];
                values[0] = UUID.randomUUID();
                values[1] = executionId;
                for (int i = 0; i < names.size(); i++) values[i + 2] = c.get(names.get(i));
                args.add(values);
            }
            if (args.isEmpty()) return;
            String sql = "INSERT INTO stress_window (id, execution_id, " + String.join(", ", names) + ") VALUES (?, ?"
                    + ", ?".repeat(names.size()) + ")";
            jdbc.batchUpdate(sql, args);
        });
    }

    /** Colonnes d'une ligne, dans un ordre fixe. */
    Map<String, Object> columns(WindowAssembler.Row row) {
        WindowMetrics m = row.metrics();
        LiveStats.Window w = m.window();
        LiveStats.Measures x = w.measures();
        LiveStats.ReceptionEvidenceCounts reception = x.businessReceptionEvidence();
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("window_index", m.windowIndex());
        c.put("start_second", (int) m.startSecond());
        c.put("end_second", (int) m.endSecond());
        c.put("duration_ms", m.durationMs());
        c.put("partial", m.partial());
        c.put("started_at", Timestamp.from(m.startedAt()));
        c.put("ended_at", Timestamp.from(m.endedAt()));
        c.put("read_at_second", m.readAtSecond());
        c.put("measures_version", WindowMetrics.MEASURES_VERSION);

        c.put("offered_rps_mean", m.load().offeredRpsMean());
        c.put("load_levels_noted", m.load().levelsNoted());
        c.put("active_virtual_users_last", m.load().activeVirtualUsersLast());
        c.put("pool_behind", m.poolBehind());
        c.put("virtual_users_started_count", x.virtualUsersStarted());
        c.put("in_flight_max", x.inFlightMax());
        c.put("in_flight_last", x.inFlightLast());

        long failures = x.results() - x.successes();
        c.put("launched_count", x.launched());
        c.put("throttle_replays_count", x.throttleReplays());
        c.put("retries_count", x.retries());
        c.put("successes_count", x.successes());
        c.put("failures_count", failures);
        c.put("results_count", x.results());
        c.put("launched_rps", m.rate(x.launched()));
        c.put("results_rps", m.rate(x.results()));
        c.put("http_responses_count", reception.httpResponses());
        c.put("not_received_count", reception.notReceived());
        c.put("indeterminate_count", reception.indeterminate());

        long completed = w.requests() + w.throttled();
        c.put("completed_count", completed);
        c.put("throughput_rps", m.rate(completed));
        c.put("responses_count", w.responses());
        c.put("timeouts_count", w.timeouts());
        c.put("connections_refused_count", w.connectionsRefused());
        c.put("too_many_requests_count", w.tooManyRequests());
        c.put("unavailable_count", w.unavailable());

        c.put("latency_samples", x.latencySamples());
        c.put("p50_ms", x.p50Ms());
        c.put("p95_ms", x.p95Ms());
        c.put("p99_ms", x.p99Ms());
        c.put("p95_coarse_ms", w.p95Ms());
        c.put("avg_response_ms", w.avgResponseTimeMs());

        c.put("auxiliary_launched_count", x.auxiliaryLaunched());
        c.put("auxiliary_completed_count", x.auxiliaryCompleted());
        LiveStats.PaceLateness pace = x.pace();
        c.put("pace_wakeups_count", pace.wakeups());
        c.put("pace_wake_lag_p95_us", pace.wakeLagP95Micros());
        c.put("pace_wake_lag_max_us", pace.wakeLagMaxMicros());
        c.put("pace_late_takes_count", pace.lateTakes());
        c.put("pace_late_take_max_us", pace.lateTakeMaxMicros());
        WindowMetrics.Injector injector = m.injector();
        c.put("injector_readings", injector.readings());
        c.put("injector_cpu_max_pct", injector.processCpuMaxPercent());
        c.put("injector_cpu_mean_pct", injector.processCpuMeanPercent());
        c.put("machine_cpu_max_pct", injector.machineCpuMaxPercent());
        c.put("gc_ms_total", injector.gcMillisTotal());
        c.put("gc_pct_max", injector.gcPercentMax());
        c.put("heap_used_max_mb", injector.heapUsedMaxMb());

        c.put("failures_json", json(failuresJson(x)));
        c.put("auxiliary_json", json(auxiliaryJson(x)));
        c.put("per_second_json", json(perSecondJson(m)));

        V1WindowSnapshot v1 = row.v1();
        c.put("v1_status", row.v1Status().name());
        c.put("v1_not_judged_reason", row.v1NotJudged() == null ? null : row.v1NotJudged().name());
        c.put("v1_phase", row.v1Phase() == null ? null : row.v1Phase().name());
        c.put("v1_limit", v1 == null || v1.limit() == null ? null : v1.limit().name());
        c.put("v1_judged_at_second", v1 == null ? null : v1.judgedAtSecond());
        c.put("v1_response_time", v1 == null ? null : v1.responseTime().name());
        c.put("v1_refusals", v1 == null ? null : v1.refusals().name());
        c.put("v1_throughput", v1 == null ? null : v1.throughput().name());
        c.put("v1_response_time_streak", v1 == null ? null : v1.responseTimeStreak());
        c.put("v1_refusals_streak", v1 == null ? null : v1.refusalsStreak());
        c.put("v1_throughput_streak", v1 == null ? null : v1.throughputStreak());
        c.put("v1_response_time_reason", v1 == null || v1.responseTimeReason() == null ? null : v1.responseTimeReason().name());
        c.put("v1_refusals_reason", v1 == null || v1.refusalsReason() == null ? null : v1.refusalsReason().name());
        c.put("v1_throughput_reason", v1 == null || v1.throughputReason() == null ? null : v1.throughputReason().name());
        c.put("v1_p95_ms", v1 == null ? null : v1.p95Ms());
        c.put("v1_completed_count", v1 == null ? null : v1.completed());
        c.put("v1_throughput_rps", v1 == null ? null : v1.throughputRps());
        c.put("v1_refusal_pct", v1 == null ? null : v1.refusalPercent());
        c.put("v1_offered_rps", v1 == null ? null : v1.offeredRps());
        c.put("v1_rising", v1 == null ? null : v1.rising());
        c.put("v1_pool_at_limit", v1 == null ? null : v1.poolAtLimit());
        c.put("v1_pool_behind", v1 == null ? null : v1.poolBehind());
        c.put("v1_baseline_p95_ms", v1 == null ? null : v1.baselineP95Ms());
        return c;
    }

    private static Map<String, Object> failuresJson(LiveStats.Measures x) {
        Map<String, Object> json = new LinkedHashMap<>();
        for (FailureKind kind : FailureKind.values()) json.put(kind.name() + "_count", x.failures(kind));
        return json;
    }

    private static Map<String, Object> auxiliaryJson(LiveStats.Measures x) {
        Map<String, Object> json = new LinkedHashMap<>();
        for (AuxiliaryKind kind : AuxiliaryKind.values()) {
            LiveStats.AuxiliaryCounts a = x.auxiliary(kind);
            Map<String, Object> counts = new LinkedHashMap<>();
            counts.put("launched_count", a.launched());
            counts.put("completed_count", a.completed());
            counts.put("failures_count", a.failures());
            counts.put("response_time_total_ms", a.responseTimeTotalMs());
            counts.put("response_time_max_ms", a.maxResponseTimeMs());
            json.put(kind.name(), counts);
        }
        return json;
    }

    private static List<Map<String, Object>> perSecondJson(WindowMetrics m) {
        List<Map<String, Object>> json = new ArrayList<>();
        for (WindowMetrics.PerSecond s : m.perSecond()) {
            Map<String, Object> second = new LinkedHashMap<>();
            second.put("second", s.second());
            second.put("launched_count", s.launched());
            second.put("throttle_replays_count", s.throttleReplays());
            second.put("results_count", s.results());
            Map<String, Object> aux = new LinkedHashMap<>();
            for (AuxiliaryKind kind : AuxiliaryKind.values()) aux.put(kind.name(), s.auxiliaryLaunched().getOrDefault(kind, 0L));
            second.put("auxiliary_launched_count", aux);
            second.put("virtual_users_started_count", s.virtualUsersStarted());
            second.put("in_flight_max", s.inFlightMax());
            json.add(second);
        }
        return json;
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Fenêtre non sérialisable", e);
        }
    }

    // ---- Lecture ----

    /** Historique d'une execution ; 404 si elle n'existe pas, available = false si elle n'a pas d'historique. */
    public StressWindowHistoryResponse history(UUID executionId) {
        List<Map<String, Object>> execution = jdbc.queryForList(
                "SELECT status, stress_window_status, stress_windows_written, stress_windows_lost FROM execution WHERE id = ?", executionId);
        if (execution.isEmpty()) throw new ResourceNotFoundException("Execution introuvable : " + executionId);
        Map<String, Object> e = execution.get(0);
        String stored = (String) e.get("stress_window_status");
        if (stored == null) return new StressWindowHistoryResponse(executionId, false, null, false, null, null, List.of(), List.of());
        ExecutionStatus executionStatus = ExecutionStatus.valueOf((String) e.get("status"));
        Long written = e.get("stress_windows_written") == null ? null : ((Number) e.get("stress_windows_written")).longValue();
        Long lost = e.get("stress_windows_lost") == null ? null : ((Number) e.get("stress_windows_lost")).longValue();
        String status = StressWindowRecorder.Status.RECORDING.name().equals(stored) && !executionStatus.isActive() ? "INTERRUPTED" : stored;

        List<StressWindowResponse> windows = jdbc.query("SELECT * FROM stress_window WHERE execution_id = ? ORDER BY window_index",
                (rs, n) -> window(rs), executionId);
        List<Integer> missing = new ArrayList<>();
        int expected = 0;
        for (StressWindowResponse w : windows) {
            for (; expected < w.windowIndex(); expected++) missing.add(expected);
            expected = w.windowIndex() + 1;
        }
        boolean complete = StressWindowRecorder.Status.COMPLETE.name().equals(status) && missing.isEmpty() && lost != null && lost == 0
                && written != null && written == windows.size();
        return new StressWindowHistoryResponse(executionId, true, status, complete, written, lost, missing, windows);
    }

    private StressWindowResponse window(ResultSet rs) throws SQLException {
        return new StressWindowResponse(rs.getInt("window_index"), rs.getLong("start_second"), rs.getLong("end_second"),
                rs.getLong("duration_ms"), rs.getBoolean("partial"), rs.getTimestamp("started_at").toInstant(),
                rs.getTimestamp("ended_at").toInstant(), rs.getLong("read_at_second"), rs.getInt("measures_version"),
                new StressWindowResponse.Load(d(rs, "offered_rps_mean"), rs.getInt("load_levels_noted"), i(rs, "active_virtual_users_last"),
                        b(rs, "pool_behind"), rs.getLong("virtual_users_started_count"), l(rs, "in_flight_max"), l(rs, "in_flight_last")),
                new StressWindowResponse.Operations(rs.getLong("launched_count"), rs.getLong("throttle_replays_count"),
                        rs.getLong("retries_count"), rs.getLong("successes_count"), rs.getLong("failures_count"), rs.getLong("results_count"),
                        d(rs, "launched_rps"), d(rs, "results_rps"), rs.getLong("http_responses_count"),
                        rs.getLong("not_received_count"), rs.getLong("indeterminate_count")),
                new StressWindowResponse.V1Counters(rs.getLong("completed_count"), d(rs, "throughput_rps"),
                        rs.getLong("responses_count"), rs.getLong("timeouts_count"), rs.getLong("connections_refused_count"),
                        rs.getLong("too_many_requests_count"), rs.getLong("unavailable_count")),
                new StressWindowResponse.Latency(rs.getLong("latency_samples"), l(rs, "p50_ms"), l(rs, "p95_ms"), l(rs, "p99_ms"),
                        l(rs, "p95_coarse_ms"), l(rs, "avg_response_ms")),
                new StressWindowResponse.Auxiliary(rs.getLong("auxiliary_launched_count"), rs.getLong("auxiliary_completed_count")),
                new StressWindowResponse.Pace(rs.getLong("pace_wakeups_count"), l(rs, "pace_wake_lag_p95_us"), rs.getLong("pace_wake_lag_max_us"),
                        rs.getLong("pace_late_takes_count"), rs.getLong("pace_late_take_max_us")),
                new StressWindowResponse.Injector(rs.getInt("injector_readings"), d(rs, "injector_cpu_max_pct"),
                        d(rs, "injector_cpu_mean_pct"), d(rs, "machine_cpu_max_pct"), l(rs, "gc_ms_total"), d(rs, "gc_pct_max"),
                        l(rs, "heap_used_max_mb")),
                tree(rs.getString("failures_json")), tree(rs.getString("auxiliary_json")), tree(rs.getString("per_second_json")),
                new StressWindowResponse.V1Snapshot(rs.getString("v1_status"), rs.getString("v1_not_judged_reason"), rs.getString("v1_phase"),
                        rs.getString("v1_limit"), l(rs, "v1_judged_at_second"),
                        criterion(rs, "v1_response_time"), criterion(rs, "v1_refusals"), criterion(rs, "v1_throughput"),
                        l(rs, "v1_p95_ms"), l(rs, "v1_completed_count"), d(rs, "v1_throughput_rps"), d(rs, "v1_refusal_pct"),
                        d(rs, "v1_offered_rps"), b(rs, "v1_rising"), b(rs, "v1_pool_at_limit"), b(rs, "v1_pool_behind"),
                        l(rs, "v1_baseline_p95_ms")));
    }

    private static StressWindowResponse.Criterion criterion(ResultSet rs, String column) throws SQLException {
        String verdict = rs.getString(column);
        return verdict == null ? null : new StressWindowResponse.Criterion(verdict, i(rs, column + "_streak"), rs.getString(column + "_reason"));
    }

    private JsonNode tree(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Fenêtre illisible", e);
        }
    }

    private static Long l(ResultSet rs, String column) throws SQLException {
        long v = rs.getLong(column);
        return rs.wasNull() ? null : v;
    }

    private static Integer i(ResultSet rs, String column) throws SQLException {
        int v = rs.getInt(column);
        return rs.wasNull() ? null : v;
    }

    private static Double d(ResultSet rs, String column) throws SQLException {
        double v = rs.getDouble(column);
        return rs.wasNull() ? null : v;
    }

    private static Boolean b(ResultSet rs, String column) throws SQLException {
        boolean v = rs.getBoolean(column);
        return rs.wasNull() ? null : v;
    }
}

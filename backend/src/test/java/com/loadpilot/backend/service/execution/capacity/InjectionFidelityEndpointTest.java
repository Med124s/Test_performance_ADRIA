package com.loadpilot.backend.service.execution.capacity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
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
import com.loadpilot.backend.service.execution.StepOutcome;
import com.loadpilot.backend.service.execution.StressTestSupport;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * Endpoint de fidelite d'injection (P4-QI) sur un historique reellement enregistre (H2) : a partir de 50 s, la consigne
 * est de 10 req/s mais seules 6 operations sont lancees chaque seconde (LoadPilot limite). Les fenetres 10 et 11 sont
 * limitees par LoadPilot ; le statut de l'execution ne change pas.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class InjectionFidelityEndpointTest {

    private static final RequestPostProcessor AS_SUPER_ADMIN = jwt().authorities(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"));
    private static final RequestPostProcessor AS_VIEWER = jwt().authorities(new SimpleGrantedAuthority("ROLE_VIEWER"));
    private static final long START = 1_000_000_000L;

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private ScenarioRepository scenarioRepository;
    @Autowired private ExecutionRepository executionRepository;
    @Autowired private StressWindowStore store;

    @MockBean private JwtDecoder jwtDecoder;

    private UUID execution(ExecutionStatus status) throws Exception {
        String app = mockMvc.perform(post("/api/applications").with(AS_SUPER_ADMIN).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", "injection-fidelity-" + UUID.randomUUID(),
                        "url", "http://example.com/" + UUID.randomUUID())))).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String scenario = mockMvc.perform(post("/api/scenarios").with(AS_SUPER_ADMIN).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("applicationId", objectMapper.readTree(app).get("id").asText(), "name", "s"))))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        var entity = scenarioRepository.findById(UUID.fromString(objectMapper.readTree(scenario).get("id").asText())).orElseThrow();
        return executionRepository.saveAndFlush(Execution.builder().scenario(entity).startedAt(Instant.now()).status(status)
                .totalSteps(0).successfulSteps(0).failedSteps(0).build()).getId();
    }

    /** Une seconde : consigne "offered" notee, "launched" operations lancees, toutes reussies en 100 ms. */
    private static void second(LiveStats live, AtomicLong clock, long s, double offered, int launched) {
        clock.set(START + TimeUnit.SECONDS.toNanos(s));
        live.recordLoadLevel(offered);
        for (int i = 0; i < launched; i++) {
            live.requestLaunched();
            live.record(-1, new StepOutcome(null, 200, 100, true, null, Instant.now()));
        }
    }

    /** Test simule de 62 s : 2 req/s jusqu'a 40 s, 5 req/s jusqu'a 50 s, puis consigne 10 req/s pour 6 lancees ; fenetre 12 partielle. */
    private void record(UUID executionId) {
        AtomicLong clock = new AtomicLong(START);
        RunningExecutionHandle handle = new RunningExecutionHandle();
        LiveStats live = StressTestSupport.liveStats(handle, clock::get);
        StressTestSupport.ramp(handle, live, clock::get, 200, 500);
        StressWindowRecorder recorder = StressWindowRecorder.start(executionId, handle, store, 6, 60_000, clock::get,
                () -> Instant.parse("2026-12-30T10:00:00Z").toEpochMilli(), false);
        Supplier<BreakpointWatcher.Outcome> watcher = StressTestSupport.watcher(handle, recorder.v1Observer());
        for (long s = 0; s < 62; s++) {
            if (s < 2) clock.set(START + TimeUnit.SECONDS.toNanos(s));
            else if (s < 40) second(live, clock, s, 2, 2);
            else if (s < 50) second(live, clock, s, 5, 5);
            else second(live, clock, s, 10, 6);
            watcher.get();
            recorder.sample();
        }
        recorder.v1Observer().onEnded(BreakpointWatcher.WatchEnd.STOPPED);
        clock.set(START + TimeUnit.SECONDS.toNanos(62));
        recorder.close(clock.get());
        assertThat(recorder.status()).isEqualTo(StressWindowRecorder.Status.COMPLETE);
    }

    private JsonNode fidelity(UUID executionId) throws Exception {
        String body = mockMvc.perform(get("/api/executions/" + executionId + "/injection-fidelity").with(AS_VIEWER))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readTree(body);
    }

    @Test
    void recordedHistory_loadPilotSendingSixOfTen_isLimitedByLoadPilot_executionStatusUntouched() throws Exception {
        UUID id = execution(ExecutionStatus.SUCCESS);
        record(id);

        JsonNode r = fidelity(id);
        assertThat(r.get("decisional").asBoolean()).isFalse();
        assertThat(r.get("state").asText()).isEqualTo("COMPLETE");
        assertThat(r.at("/settings/version").asText()).isEqualTo("P4-QI-1");

        JsonNode windows = r.get("windows");
        assertThat(windows).hasSize(13);
        assertThat(windows.get(0).get("notJudgedReason").asText()).as("consigne notee sur 3 secondes seulement").isEqualTo("LOAD_LEVELS_MISSING");
        assertThat(windows.get(5).get("notJudgedReason").asText()).isEqualTo("TOO_FEW_EXPECTED");
        assertThat(windows.get(5).get("qi").asDouble()).isEqualTo(1.0);
        assertThat(windows.get(8).get("status").asText()).isEqualTo("NORMAL");
        assertThat(windows.get(8).get("transition").asBoolean()).isTrue();
        assertThat(windows.get(10).get("status").asText()).isEqualTo("LIMITED_BY_LOADPILOT");
        assertThat(windows.get(10).get("expectedOperations").asDouble()).isEqualTo(50.0);
        assertThat(windows.get(10).get("launchedOperations").asLong()).isEqualTo(30);
        assertThat(windows.get(12).get("notJudgedReason").asText()).isEqualTo("PARTIAL_WINDOW");

        JsonNode summary = r.get("summary");
        assertThat(summary.get("judgedWindows").asInt()).isEqualTo(4);
        assertThat(summary.get("limitedWindows").asInt()).isEqualTo(2);
        assertThat(summary.get("firstLimitedWindow").asInt()).isEqualTo(10);
        assertThat(summary.get("minQi").asDouble()).isCloseTo(0.6, within(1e-12));
        assertThat(summary.get("overallQi").asDouble()).isCloseTo(110 / 150.0, within(1e-12));

        assertThat(executionRepository.findById(id).orElseThrow().getStatus()).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(fidelity(id)).as("meme historique, meme resultat").isEqualTo(r);
    }

    @Test
    void withoutHistory_isNotAvailable_andUnknownExecutionIs404() throws Exception {
        assertThat(fidelity(execution(ExecutionStatus.SUCCESS)).get("state").asText()).isEqualTo("NOT_AVAILABLE");
        mockMvc.perform(get("/api/executions/" + UUID.randomUUID() + "/injection-fidelity").with(AS_VIEWER))
                .andExpect(status().isNotFound());
    }
}

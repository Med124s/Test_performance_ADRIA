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
 * Endpoint de capacite maximale soutenable (CAP-OBS) sur un historique reellement enregistre (H2) : reponses en 100 ms
 * jusqu'a 50 s, puis en 1 s a 10 req/s. Latence severe confirmee des la fenetre 10 : capacite = fenetre 9 (5 operations
 * lancees par seconde) ; le statut de l'execution ne change pas.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SustainableCapacityEndpointTest {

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
                .content(objectMapper.writeValueAsString(Map.of("name", "sustainable-capacity-" + UUID.randomUUID(),
                        "url", "http://example.com/" + UUID.randomUUID())))).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String scenario = mockMvc.perform(post("/api/scenarios").with(AS_SUPER_ADMIN).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("applicationId", objectMapper.readTree(app).get("id").asText(), "name", "s"))))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        var entity = scenarioRepository.findById(UUID.fromString(objectMapper.readTree(scenario).get("id").asText())).orElseThrow();
        return executionRepository.saveAndFlush(Execution.builder().scenario(entity).startedAt(Instant.now()).status(status)
                .totalSteps(0).successfulSteps(0).failedSteps(0).build()).getId();
    }

    /** Une seconde : consigne "rate" notee, "rate" operations lancees, toutes reussies en "durationMs". */
    private static void second(LiveStats live, AtomicLong clock, long s, int rate, long durationMs) {
        clock.set(START + TimeUnit.SECONDS.toNanos(s));
        live.recordLoadLevel(rate);
        for (int i = 0; i < rate; i++) {
            live.requestLaunched();
            live.record(-1, new StepOutcome(null, 200, durationMs, true, null, Instant.now()));
        }
    }

    /** Test simule de 67 s : 2 req/s jusqu'a 40 s, 5 req/s jusqu'a 50 s, puis 10 req/s a 1 s de reponse ; fenetre 13 partielle. */
    private void record(UUID executionId) {
        AtomicLong clock = new AtomicLong(START);
        RunningExecutionHandle handle = new RunningExecutionHandle();
        LiveStats live = StressTestSupport.liveStats(handle, clock::get);
        StressTestSupport.ramp(handle, live, clock::get, 200, 500);
        StressWindowRecorder recorder = StressWindowRecorder.start(executionId, handle, store, 6, 60_000, clock::get,
                () -> Instant.parse("2026-12-30T10:00:00Z").toEpochMilli(), false);
        Supplier<BreakpointWatcher.Outcome> watcher = StressTestSupport.watcher(handle, recorder.v1Observer());
        for (long s = 0; s < 67; s++) {
            if (s < 2) clock.set(START + TimeUnit.SECONDS.toNanos(s));
            else if (s < 40) second(live, clock, s, 2, 100);
            else if (s < 50) second(live, clock, s, 5, 100);
            else second(live, clock, s, 10, 1000);
            watcher.get();
            recorder.sample();
        }
        recorder.v1Observer().onEnded(BreakpointWatcher.WatchEnd.STOPPED);
        clock.set(START + TimeUnit.SECONDS.toNanos(67));
        recorder.close(clock.get());
        assertThat(recorder.status()).isEqualTo(StressWindowRecorder.Status.COMPLETE);
    }

    private JsonNode capacity(UUID executionId) throws Exception {
        String body = mockMvc.perform(get("/api/executions/" + executionId + "/sustainable-capacity").with(AS_VIEWER))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readTree(body);
    }

    @Test
    void recordedHistory_severeLatencyFromWindow10_capacityIsWindow9_executionStatusUntouched() throws Exception {
        UUID id = execution(ExecutionStatus.SUCCESS);
        record(id);

        JsonNode r = capacity(id);
        assertThat(r.get("decisional").asBoolean()).isFalse();
        assertThat(r.get("state").asText()).isEqualTo("COMPLETE");
        assertThat(r.at("/settings/version").asText()).isEqualTo("CAP-1");

        JsonNode result = r.get("result");
        assertThat(result.get("kind").asText()).isEqualTo("SUSTAINABLE_CAPACITY");
        assertThat(result.get("window").asInt()).isEqualTo(9);
        assertThat(result.get("capacityOpsPerSecond").asDouble()).isCloseTo(5.0, within(1e-9));
        assertThat(result.get("offeredRpsMean").asDouble()).isCloseTo(5.0, within(1e-9));
        assertThat(result.get("onsetWindow").asInt()).isEqualTo(10);
        assertThat(result.get("onsetCriteria")).hasSize(1);
        assertThat(result.get("onsetCriteria").get(0).asText()).isEqualTo("SEVERE_LATENCY");
        assertThat(result.get("boundUnit").asText()).isEqualTo("OPERATIONS");
        assertThat(result.get("lowerBound").asDouble()).isCloseTo(5.0, within(1e-9));
        assertThat(result.get("upperBound").asDouble()).isCloseTo(10.0, within(1e-9));
        assertThat(r.get("stableWindows").toString()).isEqualTo("[8,9]");
        assertThat(r.get("excludedByInjection")).isEmpty();

        JsonNode windows = r.get("windows");
        assertThat(windows).hasSize(6);
        assertThat(windows.get(2).get("severeLatency").asText()).isEqualTo("V");
        assertThat(windows.get(5).get("severeLatency").asText()).as("fenetre 13 partielle").isEqualTo("DM");

        assertThat(executionRepository.findById(id).orElseThrow().getStatus()).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(capacity(id)).as("meme historique, meme resultat").isEqualTo(r);
    }

    @Test
    void withoutHistory_isNotAvailable_andUnknownExecutionIs404() throws Exception {
        assertThat(capacity(execution(ExecutionStatus.SUCCESS)).get("state").asText()).isEqualTo("NOT_AVAILABLE");
        mockMvc.perform(get("/api/executions/" + UUID.randomUUID() + "/sustainable-capacity").with(AS_VIEWER))
                .andExpect(status().isNotFound());
    }
}

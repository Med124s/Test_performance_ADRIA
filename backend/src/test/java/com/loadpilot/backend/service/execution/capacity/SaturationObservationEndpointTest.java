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
 * Endpoint de saturation (SAT-OBS) sur un historique reellement enregistre (H2) : 2 req/s jusqu'a 40 s, puis 10 x (k - 7)
 * req/s pendant la fenetre k ; au-dela de 30 req/s, le surplus repond 500 en 20 ms (debit traite plafonne a 30). Saturation
 * confirmee en fenetre 15, genou en 11, plateau 30 req/s ; le statut de l'execution ne change pas.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SaturationObservationEndpointTest {

    private static final RequestPostProcessor AS_SUPER_ADMIN = jwt().authorities(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"));
    private static final RequestPostProcessor AS_VIEWER = jwt().authorities(new SimpleGrantedAuthority("ROLE_VIEWER"));
    private static final long START = 1_000_000_000L;
    private static final int CAP = 30;

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private ScenarioRepository scenarioRepository;
    @Autowired private ExecutionRepository executionRepository;
    @Autowired private StressWindowStore store;

    @MockBean private JwtDecoder jwtDecoder;

    private UUID execution(ExecutionStatus status) throws Exception {
        String app = mockMvc.perform(post("/api/applications").with(AS_SUPER_ADMIN).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", "saturation-" + UUID.randomUUID(),
                        "url", "http://example.com/" + UUID.randomUUID())))).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String scenario = mockMvc.perform(post("/api/scenarios").with(AS_SUPER_ADMIN).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("applicationId", objectMapper.readTree(app).get("id").asText(), "name", "s"))))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        var entity = scenarioRepository.findById(UUID.fromString(objectMapper.readTree(scenario).get("id").asText())).orElseThrow();
        return executionRepository.saveAndFlush(Execution.builder().scenario(entity).startedAt(Instant.now()).status(status)
                .totalSteps(0).successfulSteps(0).failedSteps(0).build()).getId();
    }

    /** Une seconde : consigne "rate" notee, "rate" operations lancees ; CAP reussies en 100 ms, le reste en 500 en 20 ms. */
    private static void second(LiveStats live, AtomicLong clock, long s, int rate) {
        clock.set(START + TimeUnit.SECONDS.toNanos(s));
        live.recordLoadLevel(rate);
        for (int i = 0; i < rate; i++) {
            live.requestLaunched();
            StepOutcome outcome = i < CAP
                    ? new StepOutcome(null, 200, 100, true, null, Instant.now())
                    : new StepOutcome(null, 500, 20, false, "HTTP 500", Instant.now());
            live.record(-1, outcome);
        }
    }

    /** Test simule de 100 s, 20 fenetres completes. */
    private void record(UUID executionId) {
        AtomicLong clock = new AtomicLong(START);
        RunningExecutionHandle handle = new RunningExecutionHandle();
        LiveStats live = StressTestSupport.liveStats(handle, clock::get);
        StressTestSupport.ramp(handle, live, clock::get, 200, 500);
        StressWindowRecorder recorder = StressWindowRecorder.start(executionId, handle, store, 6, 60_000, clock::get,
                () -> Instant.parse("2026-12-31T10:00:00Z").toEpochMilli(), false);
        Supplier<BreakpointWatcher.Outcome> watcher = StressTestSupport.watcher(handle, recorder.v1Observer());
        for (long s = 0; s < 100; s++) {
            if (s < 2) clock.set(START + TimeUnit.SECONDS.toNanos(s));
            else if (s < 40) second(live, clock, s, 2);
            else second(live, clock, s, 10 * ((int) (s / 5) - 7));
            watcher.get();
            recorder.sample();
        }
        recorder.v1Observer().onEnded(BreakpointWatcher.WatchEnd.STOPPED);
        clock.set(START + TimeUnit.SECONDS.toNanos(100));
        recorder.close(clock.get());
        assertThat(recorder.status()).isEqualTo(StressWindowRecorder.Status.COMPLETE);
    }

    private JsonNode saturation(UUID executionId) throws Exception {
        String body = mockMvc.perform(get("/api/executions/" + executionId + "/saturation-observation").with(AS_VIEWER))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readTree(body);
    }

    @Test
    void recordedHistory_treatedThroughputCappedAt30_confirmedSaturation_executionStatusUntouched() throws Exception {
        UUID id = execution(ExecutionStatus.SUCCESS);
        record(id);

        JsonNode r = saturation(id);
        assertThat(r.get("decisional").asBoolean()).isFalse();
        assertThat(r.get("state").asText()).isEqualTo("COMPLETE");
        assertThat(r.at("/settings/version").asText()).isEqualTo("SAT-1");

        JsonNode result = r.get("result");
        assertThat(result.get("kind").asText()).isEqualTo("CONFIRMED");
        assertThat(result.get("firstTrueWindow").asInt()).isEqualTo(13);
        assertThat(result.get("confirmedWindow").asInt()).isEqualTo(15);
        assertThat(result.get("kneeWindow").asInt()).isEqualTo(11);
        assertThat(result.get("kneeLaunchedRps").asDouble()).isCloseTo(40.0, within(1e-9));
        assertThat(result.get("plateauTreatedRps").asDouble()).isCloseTo(30.0, within(1e-9));

        JsonNode windows = r.get("windows");
        assertThat(windows).hasSize(12);
        assertThat(windows.get(5).get("status").asText()).isEqualTo("V");
        assertThat(windows.get(5).get("technicalErrors").asLong()).as("fenetre 13 : 300 lancees, 150 reussies").isEqualTo(150);
        assertThat(windows.get(5).get("injection").asText()).isEqualTo("NORMAL");

        assertThat(executionRepository.findById(id).orElseThrow().getStatus()).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(saturation(id)).as("meme historique, meme resultat").isEqualTo(r);
    }

    @Test
    void withoutHistory_isNotAvailable_andUnknownExecutionIs404() throws Exception {
        assertThat(saturation(execution(ExecutionStatus.SUCCESS)).get("state").asText()).isEqualTo("NOT_AVAILABLE");
        mockMvc.perform(get("/api/executions/" + UUID.randomUUID() + "/saturation-observation").with(AS_VIEWER))
                .andExpect(status().isNotFound());
    }
}

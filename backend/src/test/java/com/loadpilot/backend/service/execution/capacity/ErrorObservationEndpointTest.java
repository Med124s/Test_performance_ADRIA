package com.loadpilot.backend.service.execution.capacity;

import static org.assertj.core.api.Assertions.assertThat;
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
 * Endpoint d'observation du critere d'erreurs (P3-ERR) sur un historique reellement enregistre (H2) : test de stress
 * simule dont la cible renvoie 40 % de 500 rapides a partir de 50 s, comme R4. La V1 ne voit rien (500 ni refus ni
 * lenteur) ; l'observation, elle, confirme la degradation et la defaillance, sans toucher au statut de l'execution.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ErrorObservationEndpointTest {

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
                .content(objectMapper.writeValueAsString(Map.of("name", "error-observation-" + UUID.randomUUID(),
                        "url", "http://example.com/" + UUID.randomUUID())))).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String scenario = mockMvc.perform(post("/api/scenarios").with(AS_SUPER_ADMIN).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("applicationId", objectMapper.readTree(app).get("id").asText(), "name", "s"))))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        var entity = scenarioRepository.findById(UUID.fromString(objectMapper.readTree(scenario).get("id").asText())).orElseThrow();
        return executionRepository.saveAndFlush(Execution.builder().scenario(entity).startedAt(Instant.now()).status(status)
                .totalSteps(0).successfulSteps(0).failedSteps(0).build()).getId();
    }

    /** Une seconde de trafic : "perSecond" operations, dont "errors" en 500 rapides (20 ms) ; le reste reussit en 100 ms. */
    private static void second(LiveStats live, AtomicLong clock, long s, int perSecond, int errors) {
        clock.set(START + TimeUnit.SECONDS.toNanos(s));
        live.recordLoadLevel(perSecond);
        for (int i = 0; i < perSecond; i++) {
            live.requestLaunched();
            boolean error = i < errors;
            live.record(-1, new StepOutcome(null, error ? 500 : 200, error ? 20 : 100, !error, error ? "HTTP 500" : null, Instant.now()));
        }
    }

    /** Test simule de 66 s : 2 req/s jusqu'a 40 s, puis 5 req/s, dont 2 en 500 a partir de 50 s ; fenetre 13 partielle. */
    private void record(UUID executionId) {
        AtomicLong clock = new AtomicLong(START);
        RunningExecutionHandle handle = new RunningExecutionHandle();
        LiveStats live = StressTestSupport.liveStats(handle, clock::get);
        StressTestSupport.ramp(handle, live, clock::get, 200, 500);
        StressWindowRecorder recorder = StressWindowRecorder.start(executionId, handle, store, 6, 60_000, clock::get,
                () -> Instant.parse("2026-12-29T10:00:00Z").toEpochMilli(), false);
        Supplier<BreakpointWatcher.Outcome> watcher = StressTestSupport.watcher(handle, recorder.v1Observer());
        for (long s = 0; s < 66; s++) {
            if (s >= 2) second(live, clock, s, s < 40 ? 2 : 5, s >= 50 ? 2 : 0);
            else clock.set(START + TimeUnit.SECONDS.toNanos(s));
            assertThat(watcher.get()).as("la V1 ne voit pas les 500 rapides").isNull();
            recorder.sample();
        }
        recorder.v1Observer().onEnded(BreakpointWatcher.WatchEnd.STOPPED);
        clock.set(START + TimeUnit.SECONDS.toNanos(66));
        recorder.close(clock.get());
        assertThat(recorder.status()).isEqualTo(StressWindowRecorder.Status.COMPLETE);
    }

    private JsonNode observation(UUID executionId) throws Exception {
        String body = mockMvc.perform(get("/api/executions/" + executionId + "/error-observation").with(AS_VIEWER))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readTree(body);
    }

    @Test
    void recordedHistory_fastServerErrors_areObserved_executionStatusUntouched() throws Exception {
        UUID id = execution(ExecutionStatus.SUCCESS);
        record(id);

        JsonNode o = observation(id);
        assertThat(o.get("decisional").asBoolean()).isFalse();
        assertThat(o.get("state").asText()).isEqualTo("COMPLETE");
        assertThat(o.at("/settings/version").asText()).isEqualTo("P3-ERR-1");
        assertThat(o.at("/settings/provisional").asBoolean()).isTrue();
        assertThat(o.at("/reference/operations").asLong()).as("fenetres 2 a 7, 2 req/s").isEqualTo(60);
        assertThat(o.at("/reference/technicalErrors").asLong()).isZero();
        assertThat(o.at("/reference/enriched").asBoolean()).isFalse();

        JsonNode windows = o.get("windows");
        assertThat(windows).hasSize(6);
        assertThat(windows.get(0).get("index").asInt()).isEqualTo(8);
        assertThat(windows.get(0).get("degradation").asText()).isEqualTo("F");
        assertThat(windows.get(2).get("operations").asLong()).isEqualTo(25);
        assertThat(windows.get(2).get("technicalErrors").asLong()).isEqualTo(10);
        assertThat(windows.get(2).get("degradation").asText()).isEqualTo("V");
        assertThat(windows.get(5).get("notJudgedReason").asText()).isEqualTo("PARTIAL_WINDOW");

        assertThat(o.at("/degradation/confirmed").asBoolean()).isTrue();
        assertThat(o.at("/degradation/onsetWindow").asInt()).isEqualTo(10);
        assertThat(o.at("/degradation/confirmedWindow").asInt()).isEqualTo(12);
        assertThat(o.at("/degradation/onsetSecond").asLong()).isEqualTo(50);
        assertThat(o.at("/failure/confirmed").asBoolean()).isTrue();

        // Lecture seule : le statut de l'execution, decide par la V1, ne change pas.
        assertThat(executionRepository.findById(id).orElseThrow().getStatus()).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(observation(id)).as("meme historique, meme resultat").isEqualTo(o);
    }

    @Test
    void withoutHistory_isNotAvailable_andUnknownExecutionIs404() throws Exception {
        UUID manual = execution(ExecutionStatus.SUCCESS);
        JsonNode o = observation(manual);
        assertThat(o.get("state").asText()).isEqualTo("NOT_AVAILABLE");
        assertThat(o.get("decisional").asBoolean()).isFalse();

        mockMvc.perform(get("/api/executions/" + UUID.randomUUID() + "/error-observation").with(AS_VIEWER))
                .andExpect(status().isNotFound());
    }
}

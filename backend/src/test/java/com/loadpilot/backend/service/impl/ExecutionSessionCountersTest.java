package com.loadpilot.backend.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.loadpilot.backend.dto.response.SessionCountersResponse;
import com.loadpilot.backend.entity.AppUser;
import com.loadpilot.backend.entity.Application;
import com.loadpilot.backend.entity.Execution;
import com.loadpilot.backend.entity.Scenario;
import com.loadpilot.backend.enums.ExecutionStatus;
import com.loadpilot.backend.enums.ScenarioStatus;
import com.loadpilot.backend.repository.AppUserRepository;
import com.loadpilot.backend.repository.ApplicationRepository;
import com.loadpilot.backend.repository.ExecutionRepository;
import com.loadpilot.backend.repository.ScenarioRepository;
import com.loadpilot.backend.service.ExecutionService;
import com.loadpilot.backend.service.execution.ResultSummary;
import com.loadpilot.backend.service.execution.ScenarioExecutionOutcome;
import com.loadpilot.backend.service.execution.SessionLogin;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;

/** Compteurs de connexion du mode Session : enregistres en fin d'execution, rendus par le detail et le rapport ; absents dans les autres modes. */
@SpringBootTest
@ActiveProfiles("test")
class ExecutionSessionCountersTest {

    @Autowired private ExecutionTransactionHelper transactionHelper;
    @Autowired private ExecutionService executionService;
    @Autowired private ExecutionRepository executionRepository;
    @Autowired private ScenarioRepository scenarioRepository;
    @Autowired private ApplicationRepository applicationRepository;
    @Autowired private AppUserRepository appUserRepository;
    @MockBean private JwtDecoder jwtDecoder;

    private Execution runningExecution() {
        AppUser user = appUserRepository.saveAndFlush(AppUser.builder()
                .keycloakSubject(UUID.randomUUID().toString()).username("session-user-" + UUID.randomUUID()).enabled(true).build());
        Application app = applicationRepository.saveAndFlush(Application.builder()
                .name("session-app-" + UUID.randomUUID()).url("http://localhost:1").createdBy(user).build());
        Scenario scenario = scenarioRepository.saveAndFlush(Scenario.builder()
                .application(app).name("session-scenario-" + UUID.randomUUID()).status(ScenarioStatus.ACTIVE)
                .createdBy(user).virtualUsers(1).rampUpSeconds(0).thinkTimeMs(0).build());
        return executionRepository.saveAndFlush(Execution.builder()
                .scenario(scenario).startedAt(Instant.now()).status(ExecutionStatus.RUNNING)
                .virtualUsers(1).rampUpSeconds(0).totalSteps(1).successfulSteps(0).failedSteps(0)
                .build());
    }

    @Test
    void countersKept_atTheEndOfTheExecution() {
        Execution execution = runningExecution();
        ScenarioExecutionOutcome outcome = new ScenarioExecutionOutcome(List.of(), ExecutionStatus.SUCCESS, null,
                ResultSummary.of(List.of()), null, new SessionLogin.Counters(21, 2, 4));

        transactionHelper.finalizeExecution(execution.getId(), outcome, false);

        Execution saved = executionRepository.findById(execution.getId()).orElseThrow();
        assertThat(saved.getSessionLogins()).isEqualTo(21);
        assertThat(saved.getSessionLoginFailures()).isEqualTo(2);
        assertThat(saved.getSessionRenewals()).isEqualTo(4);
        assertThat(saved.getCsrfFetches()).isNull();
        SessionCountersResponse expected = new SessionCountersResponse(21, 2, 4);
        assertThat(executionService.getById(execution.getId(), false).session()).isEqualTo(expected);
        assertThat(executionService.getReport(execution.getId()).session()).isEqualTo(expected);
    }

    @Test
    void otherModes_noCounters() {
        Execution execution = runningExecution();

        transactionHelper.finalizeExecution(execution.getId(), new ScenarioExecutionOutcome(List.of(), ExecutionStatus.SUCCESS, null), false);

        Execution saved = executionRepository.findById(execution.getId()).orElseThrow();
        assertThat(saved.getSessionLogins()).isNull();
        assertThat(saved.getSessionRenewals()).isNull();
        assertThat(executionService.getById(execution.getId(), false).session()).isNull();
    }
}

package com.loadpilot.backend.service.execution;

import static org.assertj.core.api.Assertions.assertThat;

import com.loadpilot.backend.enums.CsvDistribution;
import com.loadpilot.backend.enums.HttpMethod;
import com.loadpilot.backend.service.http.NetworkProfile;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** Boucle d'un utilisateur virtuel (sans HTTP) : une operation lancee comptee juste avant chaque remise au StepSender, retard des departs. */
class VirtualUserLoopMeasuresTest {

    private final List<StepExecutionSpec> steps = List.of(step("A"), step("B"), step("C"));
    private final RunningExecutionHandle handle = new RunningExecutionHandle();
    private final List<StepOutcome> results = new ArrayList<>();
    /** Operations en cours vues par l'etape au moment de sa remise au StepSender. */
    private final List<Long> inFlightAtSend = new ArrayList<>();

    private static StepExecutionSpec step(String name) {
        return new StepExecutionSpec(UUID.randomUUID(), name, HttpMethod.GET, "/" + name, null, null, null, null, null, null, null, null, null);
    }

    private VirtualUserLoop.StepSender sender(Deque<Integer> statuses) {
        return (clients, step, stepNumber, variables, virtualUser, iteration, retryAfter) -> {
            inFlightAtSend.add(handle.liveStats().inFlight());
            int status = statuses.isEmpty() ? 200 : statuses.poll();
            return new StepOutcome(step.stepId(), status, 1, status < 400, status < 400 ? null : "HTTP " + status, Instant.now(),
                    virtualUser, iteration, step.url());
        };
    }

    private LiveStats.Measures run(LoadTestSpec load, PacingGate gate, Deque<Integer> statuses) {
        LiveStats live = handle.startLiveStats(steps);
        VariableSources sources = new VariableSources(List.of(), CsvDistribution.PER_VIRTUAL_USER, Map.of(), steps);
        VirtualUserLoop.Shared shared = new VirtualUserLoop.Shared(steps, load, handle, null, gate, sources, NetworkProfile.direct(), 5,
                VirtualUserCookieJar::new, sender(statuses));
        new VirtualUserLoop(shared, 0, 0, new VariableContext(Map.of(), null), results::add).run();
        return live.window(0, LiveStats.MAX_WINDOW_SECONDS).measures();
    }

    private static LoadTestSpec iterations(int n, ThrottlePolicy throttle) {
        return new LoadTestSpec(1, 0, null, n, 0, null, throttle, 0);
    }

    @Test
    void oneLaunchPerResult_countedBeforeTheSend_nothingLeftInFlight() {
        LiveStats.Measures m = run(iterations(2, ThrottlePolicy.DEFAULT), null, new ArrayDeque<>(List.of(200, 500)));

        // Iteration 0 : A, puis B en echec (iteration arretee) ; iteration 1 : A, B, C.
        assertThat(results).hasSize(5);
        assertThat(m.launched()).isEqualTo(5);
        assertThat(inFlightAtSend).as("comptee juste avant l'envoi").containsOnly(1L);
        assertThat(handle.liveStats().inFlight()).isZero();
        assertThat(m.successes()).isEqualTo(4);
        assertThat(m.failures(FailureKind.HTTP_5XX)).isEqualTo(1);
        assertThat(m.virtualUsersStarted()).isEqualTo(1);
        assertThat(m.pace().wakeups() + m.pace().lateTakes()).as("sans porte de debit").isZero();
    }

    @Test
    void replayAfterA429_takesANewSlot_countedApartFromTheNewOperations() {
        LiveStats.Measures m = run(iterations(1, new ThrottlePolicy(true, 0, 2)), null, new ArrayDeque<>(List.of(429, 429)));

        // A (429), A rejouee (429), A rejouee (200), B, C.
        assertThat(results).hasSize(5);
        assertThat(m.launched()).as("nouvelles operations : A, B, C").isEqualTo(3);
        assertThat(m.throttleReplays()).isEqualTo(2);
        assertThat(m.retries()).isZero();
        assertThat(m.results()).isEqualTo(5);
        assertThat(m.launched() + m.throttleReplays()).as("un resultat par creneau pris").isEqualTo(m.results());
        assertThat(m.failures(FailureKind.RATE_LIMITED)).isEqualTo(2);
        assertThat(inFlightAtSend).containsOnly(1L);
        assertThat(handle.liveStats().inFlight()).isZero();
    }

    @Test
    void unrespected429_isAPlainFailure_notAReplay() {
        // 429 non respecte (rejeu desactive) : echec simple, iteration arretee ; l'iteration suivante repart de zero.
        LiveStats.Measures m = run(iterations(2, ThrottlePolicy.DISABLED), null, new ArrayDeque<>(List.of(429)));

        assertThat(results).hasSize(4);
        assertThat(m.launched()).isEqualTo(4);
        assertThat(m.throttleReplays()).isZero();
    }

    @Test
    void withAPacingGate_everyDepartureReportsItsLateness() {
        AtomicLong clock = new AtomicLong(1_000_000_000L);
        // Horloge figee : chaque creneau suivant est a venir (attente reelle de 1 ms), le premier est immediat.
        PacingGate gate = PacingGate.adjustable(1_000, clock::get);

        LiveStats.Measures m = run(iterations(2, ThrottlePolicy.DEFAULT), gate, new ArrayDeque<>());

        assertThat(results).hasSize(6);
        assertThat(m.pace().wakeups() + m.pace().lateTakes()).isEqualTo(6);
        assertThat(m.pace().lateTakes()).as("premier creneau, deja ouvert").isEqualTo(1);
    }
}

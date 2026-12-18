package com.loadpilot.backend.service.execution;

import static org.assertj.core.api.Assertions.assertThat;

import com.loadpilot.backend.enums.HttpMethod;
import com.loadpilot.backend.service.http.NetworkErrors;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * Mesures V2 de LiveStats (P1) : nouvelles operations lancees, rejeux apres un 429, en cours, reussites et natures d'echec,
 * indices de reception, P50 / P95 / P99 a 5 % et leur nombre de reponses, nouveaux essais, requetes annexes par type, VUs crees,
 * retard des departs ; et compteurs de la V1 identiques avec ou sans ces mesures.
 */
class LiveStatsMeasuresTest {

    /** Horloge simulee : seconde courante reglable. */
    private static final class FakeClock {
        long nanos = 1_000_000_000L;

        void second(long s) {
            nanos = 1_000_000_000L + TimeUnit.SECONDS.toNanos(s) + 1;
        }
    }

    private static final StepExecutionSpec STEP = spec();
    private final FakeClock clock = new FakeClock();
    private final LiveStats stats = new LiveStats(List.of(STEP), () -> clock.nanos);

    private static StepExecutionSpec spec() {
        return new StepExecutionSpec(UUID.randomUUID(), "a", HttpMethod.GET, "/x", null, null, null, null, null, null, null, null, null);
    }

    private static StepOutcome response(int status, long ms) {
        return new StepOutcome(null, status, ms, status < 400, null, Instant.now());
    }

    private static StepOutcome noResponse(String networkError) {
        return new StepOutcome(null, null, 5, false, "echec", Instant.now(), null, null, null, null, networkError);
    }

    private LiveStats.Measures measures(long from, long to) {
        return stats.window(from, to).measures();
    }

    @Test
    void launchedAndInFlight_takenAtLaunchTime_notFromTheTarget() {
        clock.second(0);
        stats.requestLaunched();
        stats.requestLaunched();
        stats.requestLaunched();
        assertThat(stats.inFlight()).isEqualTo(3);
        stats.record(0, response(200, 100));
        clock.second(1);
        stats.record(0, response(200, 100));
        stats.requestLaunched();

        assertThat(measures(0, 1).launched()).isEqualTo(3);
        assertThat(measures(0, 1).inFlightMax()).isEqualTo(3);
        assertThat(measures(0, 1).inFlightLast()).as("releve a la fin de la seconde 0").isEqualTo(2);
        assertThat(measures(1, 2).inFlightLast()).isEqualTo(2);
        assertThat(measures(0, 2).launched()).isEqualTo(4);
        assertThat(measures(0, 2).inFlightLast()).as("derniere seconde de la fenetre").isEqualTo(2);

        // Operation coupee par l'annulation : plus en cours, jamais negatif.
        stats.requestDropped();
        stats.requestDropped();
        stats.requestDropped();
        assertThat(stats.inFlight()).isZero();
        assertThat(measures(5, 6).inFlightMax()).as("seconde sans evenement").isNull();
    }

    @Test
    void successesAndFailuresByKind_429RespectedIncluded() {
        clock.second(0);
        stats.record(0, response(200, 10));
        stats.record(0, response(404, 10));
        stats.record(0, response(500, 10));
        stats.record(0, response(503, 10));
        stats.record(0, response(429, 10), true);
        stats.record(0, noResponse(NetworkErrors.TIMEOUT));
        stats.record(0, noResponse(NetworkErrors.CONNECTION_REFUSED));
        stats.record(0, noResponse(NetworkErrors.DNS));
        stats.record(0, noResponse(NetworkErrors.TLS));
        stats.record(0, noResponse("NETWORK"));
        stats.record(0, noResponse(NetworkErrors.INTERRUPTED));
        stats.record(0, noResponse(null));
        stats.record(0, new StepOutcome(null, 200, 10, false, "assertion", Instant.now()));

        LiveStats.Measures m = measures(0, 1);
        assertThat(m.successes()).isEqualTo(1);
        assertThat(m.failures(FailureKind.HTTP_4XX)).isEqualTo(1);
        assertThat(m.failures(FailureKind.HTTP_5XX)).isEqualTo(1);
        assertThat(m.failures(FailureKind.UNAVAILABLE)).isEqualTo(1);
        assertThat(m.failures(FailureKind.RATE_LIMITED)).isEqualTo(1);
        assertThat(m.failures(FailureKind.TIMEOUT)).isEqualTo(1);
        assertThat(m.failures(FailureKind.CONNECTION_REFUSED)).isEqualTo(1);
        assertThat(m.failures(FailureKind.DNS)).isEqualTo(1);
        assertThat(m.failures(FailureKind.TLS)).isEqualTo(1);
        assertThat(m.failures(FailureKind.NETWORK_OTHER)).isEqualTo(1);
        assertThat(m.failures(FailureKind.INTERRUPTED)).isEqualTo(1);
        assertThat(m.failures(FailureKind.NOT_SENT)).isEqualTo(1);
        assertThat(m.failures(FailureKind.ASSERTION)).isEqualTo(1);
        assertThat(m.failures()).hasSize(FailureKind.values().length);
        assertThat(m.technicalFailures()).isEqualTo(8);
        assertThat(m.results()).isEqualTo(13);
    }

    @Test
    void businessReceptionEvidence_httpResponsesNotReceivedIndeterminate_neverClaimsWhatTheTargetReceived() {
        clock.second(0);
        stats.record(0, response(200, 10));
        stats.record(0, response(404, 10));
        stats.record(0, response(503, 10));
        stats.record(0, response(429, 10), true);
        stats.record(0, new StepOutcome(null, 200, 10, false, "assertion", Instant.now()));
        stats.record(0, noResponse(NetworkErrors.CONNECTION_REFUSED));
        stats.record(0, noResponse(NetworkErrors.DNS));
        stats.record(0, noResponse(NetworkErrors.TIMEOUT));
        stats.record(0, noResponse(NetworkErrors.TLS));
        stats.record(0, noResponse("NETWORK"));
        stats.record(0, noResponse(NetworkErrors.INTERRUPTED));
        stats.record(0, noResponse(null));
        stats.record(0, noResponse(null));
        // Deux nouveaux essais dans le meme creneau, chacun decide sur une reponse (401, 403 CSRF).
        stats.retryTriggered();
        stats.retryTriggered();

        LiveStats.Measures m = measures(0, 1);
        assertThat(m.results()).isEqualTo(13);
        // 5 reponses enregistrees + 2 reponses suivies d'un nouvel essai ; 2 jamais parvenues ; 4 indeterminees ; 2 non parties.
        assertThat(m.businessReceptionEvidence()).isEqualTo(new LiveStats.ReceptionEvidenceCounts(13, 7, 2, 4));
        assertThat(m.businessReceptionEvidence().completedAttempts()).isEqualTo(m.results() - m.failures(FailureKind.NOT_SENT) + m.retries());
        assertThat(m.completedAttemptsTotal()).as("sans requete annexe").isEqualTo(13);
    }

    @Test
    void p50P95P99_ofReceivedResponses_within5Percent() {
        clock.second(0);
        for (long ms = 1; ms <= 1_000; ms++) stats.record(0, response(200, ms));
        stats.record(0, noResponse(NetworkErrors.TIMEOUT)); // sans reponse : hors temps de reponse

        LiveStats.Window w = stats.window(0, 1);
        assertThat(w.measures().p50Ms()).isBetween(500L, 525L);
        assertThat(w.measures().p95Ms()).isBetween(950L, 998L);
        assertThat(w.measures().p99Ms()).isBetween(990L, 1_040L);
        // P95 de la V1 : toujours a 15 % pres, calcule comme avant.
        assertThat(w.p95Ms()).isBetween(950L, 1_093L);
        assertThat(measures(3, 4).p99Ms()).as("aucune reponse").isNull();
    }

    @Test
    void auxiliaryRequests_perKind_apartFromBusinessRequests() {
        clock.second(0);
        stats.auxiliaryLaunched(AuxiliaryKind.SESSION_LOGIN);
        stats.auxiliaryLaunched(AuxiliaryKind.SESSION_LOGIN);
        stats.auxiliaryCompleted(AuxiliaryKind.SESSION_LOGIN, true, 100);
        stats.auxiliaryCompleted(AuxiliaryKind.SESSION_LOGIN, false, 300);
        stats.auxiliaryLaunched(AuxiliaryKind.CSRF_TOKEN);
        stats.auxiliaryCompleted(AuxiliaryKind.CSRF_TOKEN, true, 20);
        stats.requestLaunched();
        stats.record(0, response(200, 50));
        stats.retryTriggered();

        LiveStats.Measures m = measures(0, 1);
        assertThat(m.auxiliary(AuxiliaryKind.SESSION_LOGIN)).isEqualTo(new LiveStats.AuxiliaryCounts(2, 2, 1, 400, 300));
        assertThat(m.auxiliary(AuxiliaryKind.SESSION_LOGIN).avgResponseTimeMs()).isEqualTo(200);
        assertThat(m.auxiliary(AuxiliaryKind.CSRF_TOKEN)).isEqualTo(new LiveStats.AuxiliaryCounts(1, 1, 0, 20, 20));
        assertThat(m.auxiliary(AuxiliaryKind.APPLICATION_TOKEN)).isEqualTo(new LiveStats.AuxiliaryCounts(0, 0, 0, 0, 0));
        assertThat(m.auxiliary(AuxiliaryKind.APPLICATION_TOKEN).avgResponseTimeMs()).isNull();
        assertThat(m.auxiliaryLaunched()).isEqualTo(3);
        assertThat(m.launched()).as("requetes metier seulement").isEqualTo(1);
        assertThat(m.retries()).isEqualTo(1);
        assertThat(m.auxiliaryCompleted()).isEqualTo(3);
        assertThat(m.completedAttemptsTotal()).as("1 resultat + 1 nouvel essai + 3 annexes terminees").isEqualTo(5);
        // Les annexes ne comptent ni dans les resultats ni dans les requetes de la V1.
        assertThat(stats.window(0, 1).requests()).isEqualTo(1);
        assertThat(stats.totalRequests()).isEqualTo(1);
    }

    @Test
    void completedAttempts_excludeBusinessRequestsThatFailedBeforeBeingSent_whileLaunchedCountsTheTakenSlot() {
        clock.second(0);
        stats.requestLaunched();
        stats.requestLaunched();
        stats.record(0, response(200, 10));
        stats.record(0, noResponse(null));

        LiveStats.Measures m = measures(0, 1);
        assertThat(m.launched()).as("creneaux pris").isEqualTo(2);
        assertThat(m.businessReceptionEvidence().completedAttempts()).isEqualTo(1);
        assertThat(m.completedAttemptsTotal()).isEqualTo(1);
    }

    @Test
    void throttleReplay_takesASlotAndIsInFlight_butIsNotANewOperation() {
        clock.second(0);
        stats.requestLaunched();
        stats.record(0, response(429, 3), true);
        stats.throttleReplayLaunched();
        assertThat(stats.inFlight()).isEqualTo(1);
        stats.record(0, response(200, 10));

        LiveStats.Measures m = measures(0, 1);
        assertThat(m.launched()).isEqualTo(1);
        assertThat(m.throttleReplays()).isEqualTo(1);
        assertThat(m.retries()).isZero();
        assertThat(m.results()).as("le 429 et le rejeu ont chacun leur resultat").isEqualTo(2);
        assertThat(m.launched() + m.throttleReplays()).isEqualTo(m.results());
        assertThat(m.businessReceptionEvidence()).isEqualTo(new LiveStats.ReceptionEvidenceCounts(2, 2, 0, 0));
        assertThat(stats.inFlight()).isZero();
        // V1 : le 429 respecte reste hors des requetes et des echecs, compte en "throttled".
        assertThat(stats.window(0, 1).requests()).isEqualTo(1);
        assertThat(stats.window(0, 1).throttled()).isEqualTo(1);
    }

    @Test
    void latencySamples_countTheResponsesBehindThePercentiles_sameCountAsTheV1Responses() {
        clock.second(0);
        for (long ms = 10; ms <= 180; ms += 10) stats.record(0, response(200, ms));
        stats.record(0, response(503, 1_000));
        stats.record(0, noResponse(NetworkErrors.TIMEOUT));
        stats.record(0, noResponse(null));

        LiveStats.Window w = stats.window(0, 1);
        LiveStats.Measures m = w.measures();
        assertThat(m.latencySamples()).as("19 reponses, les echecs sans reponse exclus").isEqualTo(19);
        assertThat(m.latencySamples()).isEqualTo(w.responses());
        // Moins de 20 reponses : P95 et P99 sont la plus lente (classe de 5 % contenant 1 000 ms), P50 reste au milieu.
        assertThat(m.p95Ms()).isEqualTo(m.p99Ms()).isBetween(1_000L, 1_050L);
        assertThat(m.p50Ms()).isBetween(100L, 105L);
        assertThat(measures(4, 5).latencySamples()).as("aucune reponse").isZero();
        assertThat(measures(4, 5).p95Ms()).isNull();
    }

    @Test
    void virtualUsersStarted_perSecond() {
        clock.second(0);
        stats.virtualUserStarted();
        clock.second(1);
        stats.virtualUserStarted();
        stats.virtualUserStarted();

        assertThat(measures(0, 1).virtualUsersStarted()).isEqualTo(1);
        assertThat(measures(1, 2).virtualUsersStarted()).isEqualTo(2);
        assertThat(stats.snapshot().startedVirtualUsers()).isEqualTo(3);
    }

    @Test
    void paceLateness_wakeLagAndLateTakes() {
        clock.second(0);
        stats.paceTaken(TimeUnit.MICROSECONDS.toNanos(200), true);
        stats.paceTaken(TimeUnit.MILLISECONDS.toNanos(20), true);
        stats.paceTaken(TimeUnit.MILLISECONDS.toNanos(3), false);
        stats.paceTaken(-5, false);

        LiveStats.PaceLateness pace = measures(0, 1).pace();
        assertThat(pace.wakeups()).isEqualTo(2);
        assertThat(pace.wakeLagP95Micros()).isBetween(20_000L, 23_000L);
        assertThat(pace.wakeLagMaxMicros()).isEqualTo(20_000);
        assertThat(pace.lateTakes()).isEqualTo(2);
        assertThat(pace.lateTakeMaxMicros()).isEqualTo(3_000);
        assertThat(measures(2, 3).pace().wakeLagP95Micros()).as("aucun reveil").isNull();
    }

    @Test
    void secondsOlderThanTheRing_areForgotten() {
        clock.second(0);
        stats.requestLaunched();
        clock.second(LiveStats.MAX_WINDOW_SECONDS + 1);
        stats.requestLaunched();
        stats.requestLaunched();

        assertThat(measures(0, 1).launched()).isZero();
        assertThat(measures(LiveStats.MAX_WINDOW_SECONDS + 1, LiveStats.MAX_WINDOW_SECONDS + 2).launched()).isEqualTo(2);
    }

    @Test
    void windowsBuiltWithTheExistingConstructors_haveNoMeasures() {
        assertThat(new LiveStats.Window(10, 1).measures()).isSameAs(LiveStats.Measures.NONE);
        assertThat(new LiveStats.Window(10, 1, 2).measures()).isSameAs(LiveStats.Measures.NONE);
        assertThat(new LiveStats.Window(10, 1, 0, 5, 500, 120L, 0, 0, 0, 0, 5).measures()).isSameAs(LiveStats.Measures.NONE);
    }

    /** Champs de la V1 d'une fenetre (sans les mesures V2). */
    private static LiveStats.Window v1(LiveStats.Window w) {
        return new LiveStats.Window(w.requests(), w.failures(), w.throttled(), w.responses(), w.responseTimeTotalMs(), w.p95Ms(),
                w.timeouts(), w.connectionsRefused(), w.tooManyRequests(), w.unavailable(), w.seconds());
    }

    @Test
    void v1Counters_identical_withOrWithoutTheV2Measures() {
        FakeClock otherClock = new FakeClock();
        LiveStats plain = new LiveStats(List.of(STEP), () -> otherClock.nanos);
        for (int second = 0; second < 12; second++) {
            clock.second(second);
            otherClock.second(second);
            plain.virtualUserStarted();
            stats.virtualUserStarted();
            for (int i = 0; i < 20; i++) {
                StepOutcome outcome = i % 7 == 0 ? response(503, 5) : i % 5 == 0 ? noResponse(NetworkErrors.TIMEOUT)
                        : i == 8 ? noResponse(NetworkErrors.INTERRUPTED) : i == 9 ? noResponse(NetworkErrors.DNS)
                        : response(200, 100 + 37L * i + second);
                boolean throttled = i == 3;
                // Mesures V2 en plus, d'un seul cote.
                stats.requestLaunched();
                stats.paceTaken(TimeUnit.MILLISECONDS.toNanos(i), i % 2 == 0);
                stats.auxiliaryLaunched(AuxiliaryKind.CSRF_TOKEN);
                stats.auxiliaryCompleted(AuxiliaryKind.CSRF_TOKEN, i % 3 != 0, 40);
                if (i == 4) stats.retryTriggered();
                if (i == 6) stats.throttleReplayLaunched();
                plain.record(0, throttled ? response(429, 3) : outcome, throttled);
                stats.record(0, throttled ? response(429, 3) : outcome, throttled);
            }
            plain.recordLoadLevel(2 + second);
            stats.recordLoadLevel(2 + second);
        }

        for (int from = 0; from < 12; from++) {
            for (int to = from + 1; to <= 13; to++) {
                assertThat(v1(stats.window(from, to))).as("[%d, %d[", from, to).isEqualTo(v1(plain.window(from, to)));
            }
            assertThat(stats.loadLevelAt(from)).isEqualTo(plain.loadLevelAt(from));
        }
        assertThat(v1(stats.recentWindow(5))).isEqualTo(v1(plain.recentWindow(5)));
        assertThat(stats.snapshot()).isEqualTo(plain.snapshot());
        assertThat(stats.totalRequests()).isEqualTo(plain.totalRequests());
    }
}

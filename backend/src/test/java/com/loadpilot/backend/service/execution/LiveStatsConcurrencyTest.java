package com.loadpilot.backend.service.execution;

import static org.assertj.core.api.Assertions.assertThat;

import com.loadpilot.backend.enums.HttpMethod;
import com.loadpilot.backend.service.http.NetworkErrors;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;

/**
 * LiveStats sous concurrence : des centaines de fils jouent la meme suite d'operations (VU cree, creneau pris, rejeu
 * apres un 429, nouvel essai, requetes annexes, resultat de chaque nature, VU termine). Le resultat doit etre celui de la
 * meme suite jouee sur un seul fil, compteur par compteur : aucun increment perdu, quel que soit l'entrelacement. Pas
 * d'attente arbitraire : depart commun (verrou), fin attendue sur les taches elles-memes.
 */
class LiveStatsConcurrencyTest {

    private static final StepExecutionSpec STEP = new StepExecutionSpec(UUID.randomUUID(), "a", HttpMethod.GET, "/x", null, null, null,
            null, null, null, null, null, null);
    private static final int PER_THREAD = 2_000;

    /** Un resultat de chaque nature : reussite, 4xx, 5xx, 503, 429 respecte, assertion, et chaque cas sans reponse. */
    private static final StepOutcome[] OUTCOMES = {
            response(200, true), response(404, false), response(500, false), response(503, false), response(429, false),
            response(200, false), noResponse(NetworkErrors.TIMEOUT), noResponse(NetworkErrors.CONNECTION_REFUSED),
            noResponse(NetworkErrors.DNS), noResponse(NetworkErrors.TLS), noResponse("NETWORK"), noResponse(NetworkErrors.INTERRUPTED),
            noResponse(null), response(201, true)};

    private static StepOutcome response(int status, boolean success) {
        return new StepOutcome(null, status, 20 + status % 97, success, success ? null : "echec", Instant.now());
    }

    private static StepOutcome noResponse(String networkError) {
        return new StepOutcome(null, null, 7, false, "echec", Instant.now(), null, null, null, null, networkError);
    }

    /** Suite d'operations d'un utilisateur virtuel, identique pour tous les fils. */
    private static void play(LiveStats live) {
        live.virtualUserStarted();
        for (int j = 0; j < PER_THREAD; j++) {
            live.paceTaken(j % 3 == 0 ? TimeUnit.MILLISECONDS.toNanos(1 + j % 7) : 0, j % 2 == 0);
            if (j % 25 == 0) live.throttleReplayLaunched();
            else live.requestLaunched();
            if (j % 10 == 0) {
                AuxiliaryKind kind = AuxiliaryKind.values()[(j / 10) % AuxiliaryKind.values().length];
                live.auxiliaryLaunched(kind);
                live.auxiliaryCompleted(kind, j % 20 == 0, 10 + j % 13);
            }
            if (j % 50 == 0) live.retryTriggered();
            StepOutcome outcome = OUTCOMES[j % OUTCOMES.length];
            if (j % 97 == 0) {
                live.requestDropped();
            } else {
                live.record(0, outcome, outcome.httpStatus() != null && outcome.httpStatus() == 429);
            }
            if (j % 100 == 99) live.iterationCompleted();
        }
        live.virtualUserFinished();
    }

    /** Joue la suite sur "threads" fils en meme temps (virtuels ou de plateforme), lectures concurrentes comprises. */
    private static LiveStats concurrently(int threads, boolean virtual, LongSupplier clock) throws Exception {
        LiveStats live = new LiveStats(List.of(STEP), clock);
        CountDownLatch start = new CountDownLatch(1);
        AtomicBoolean writing = new AtomicBoolean(true);
        ExecutorService pool = virtual ? Executors.newVirtualThreadPerTaskExecutor() : Executors.newFixedThreadPool(threads + 1);
        try {
            List<Future<?>> writers = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                writers.add(pool.submit(() -> {
                    start.await();
                    play(live);
                    return null;
                }));
            }
            // Lecteur concurrent (comme le suivi en direct et le mode stress) : fenetres lues pendant les ecritures.
            Future<Long> reader = pool.submit(() -> {
                start.await();
                long reads = 0;
                do {
                    live.window(0, LiveStats.MAX_WINDOW_SECONDS);
                    live.recentWindow(5);
                    live.snapshot();
                    reads++;
                } while (writing.get());
                return reads;
            });
            start.countDown();
            for (Future<?> writer : writers) writer.get(60, TimeUnit.SECONDS);
            writing.set(false);
            assertThat(reader.get(60, TimeUnit.SECONDS)).isPositive();
        } finally {
            pool.shutdownNow();
        }
        return live;
    }

    /** Meme suite jouee "threads" fois sur un seul fil : reference sans concurrence. */
    private static LiveStats sequentially(int threads, LongSupplier clock) {
        LiveStats live = new LiveStats(List.of(STEP), clock);
        for (int t = 0; t < threads; t++) play(live);
        return live;
    }

    /** "sameSecond" : tout dans la meme seconde ; sinon la derniere valeur en cours est approchee (seconde lue hors verrou). */
    private static void assertSameCounts(LiveStats concurrent, LiveStats reference, int threads, boolean sameSecond) {
        LiveStats.Window w = concurrent.window(0, LiveStats.MAX_WINDOW_SECONDS);
        LiveStats.Window ref = reference.window(0, LiveStats.MAX_WINDOW_SECONDS);
        LiveStats.Measures m = w.measures();

        // Mesures V2 identiques, sauf le niveau d'operations en cours, qui depend de l'entrelacement.
        assertThat(m).usingRecursiveComparison().ignoringFields("inFlightMax", "inFlightLast").isEqualTo(ref.measures());
        // Compteurs de la V1 identiques.
        assertThat(new LiveStats.Window(w.requests(), w.failures(), w.throttled(), w.responses(), w.responseTimeTotalMs(), w.p95Ms(),
                w.timeouts(), w.connectionsRefused(), w.tooManyRequests(), w.unavailable(), w.seconds()))
                .isEqualTo(new LiveStats.Window(ref.requests(), ref.failures(), ref.throttled(), ref.responses(),
                        ref.responseTimeTotalMs(), ref.p95Ms(), ref.timeouts(), ref.connectionsRefused(), ref.tooManyRequests(),
                        ref.unavailable(), ref.seconds()));
        assertThat(concurrent.totalRequests()).isEqualTo(reference.totalRequests());

        // Valeurs attendues, calculees a part.
        long ops = (long) threads * PER_THREAD;
        long replays = threads * 80L;
        long dropped = threads * 21L;
        assertThat(m.launched()).isEqualTo(ops - replays);
        assertThat(m.throttleReplays()).isEqualTo(replays);
        assertThat(m.retries()).isEqualTo(threads * 40L);
        assertThat(m.results()).as("un resultat par creneau pris, hors requetes coupees").isEqualTo(ops - dropped);
        assertThat(m.launched() + m.throttleReplays()).isEqualTo(m.results() + dropped);
        assertThat(m.failures().values().stream().mapToLong(Long::longValue).sum() + m.successes()).isEqualTo(m.results());
        assertThat(m.virtualUsersStarted()).isEqualTo(threads);
        assertThat(m.auxiliaryLaunched()).isEqualTo(m.auxiliaryCompleted()).isEqualTo(threads * 200L);
        assertThat(m.pace().wakeups() + m.pace().lateTakes()).isEqualTo(ops);
        assertThat(m.businessReceptionEvidence().completedAttempts())
                .isEqualTo(m.results() - m.failures(FailureKind.NOT_SENT) + m.retries());

        assertThat(concurrent.inFlight()).as("plus rien en cours").isZero();
        if (sameSecond) assertThat(m.inFlightLast()).isZero();
        assertThat(m.inFlightMax()).isBetween(1L, (long) threads);
        LiveStats.Snapshot s = concurrent.snapshot();
        assertThat(s.startedVirtualUsers()).isEqualTo(threads);
        assertThat(s.activeVirtualUsers()).isZero();
        assertThat(s.completedIterations()).isEqualTo(threads * 20L);
        assertThat(s.requests()).isEqualTo(ops - dropped);
    }

    @Test
    void platformThreads_allInTheSameSecond_noIncrementLost() throws Exception {
        int threads = 64;
        assertSameCounts(concurrently(threads, false, () -> 0L), sequentially(threads, () -> 0L), threads, true);
    }

    @Test
    void virtualThreads_hundredsOfVirtualUsers_noIncrementLost() throws Exception {
        int threads = 500;
        assertSameCounts(concurrently(threads, true, () -> 0L), sequentially(threads, () -> 0L), threads, true);
    }

    @Test
    void secondsChangingDuringTheWrites_noIncrementLostAtTheRollover() throws Exception {
        int threads = 64;
        // Chaque lecture de l'horloge avance de 20 us : environ 30 changements de seconde pendant les ecritures, bien sous
        // les 300 secondes gardees ; meme suite d'operations, donc meme total sur la fenetre entiere.
        AtomicLong concurrentClock = new AtomicLong();
        AtomicLong referenceClock = new AtomicLong();
        LiveStats concurrent = concurrently(threads, false, () -> concurrentClock.addAndGet(20_000));
        LiveStats reference = sequentially(threads, () -> referenceClock.addAndGet(20_000));

        assertThat(concurrent.elapsedSeconds()).as("plusieurs secondes parcourues").isGreaterThan(5).isLessThan(LiveStats.MAX_WINDOW_SECONDS);
        assertSameCounts(concurrent, reference, threads, false);
    }
}

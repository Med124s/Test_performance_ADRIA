package com.loadpilot.backend.service.execution;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** Retard des departs sur leur creneau (mesure V2) : arrivee tardive sans attente, ou retard du reveil apres attente. */
class PacingGateLatenessTest {

    private static final long MS = TimeUnit.MILLISECONDS.toNanos(1);

    private record Taken(long lateNanos, boolean slept) {
    }

    @Test
    void takerArrivingAfterItsSlot_lateBy50ms_withoutWaiting() {
        AtomicLong clock = new AtomicLong(1_000_000_000L);
        PacingGate gate = PacingGate.adjustable(10, clock::get);
        List<Taken> taken = new ArrayList<>();

        assertThat(gate.acquire((late, slept) -> taken.add(new Taken(late, slept)))).isTrue();
        // Creneau suivant a +100 ms ; le preneur arrive a +150 ms.
        clock.addAndGet(150 * MS);
        assertThat(gate.acquire((late, slept) -> taken.add(new Taken(late, slept)))).isTrue();

        assertThat(taken).containsExactly(new Taken(0, false), new Taken(50 * MS, false));
        assertThat(gate.drainMissedSlots()).as("rythme inchange : aucun creneau abandonne").isZero();
    }

    @Test
    void takerWaitingForItsSlot_reportsTheWakeLag() {
        // Porte fixe sur l'horloge reelle : 20 req/s, premier creneau a sa creation, second 50 ms apres. Preneur cree et
        // mesure demarree avant la porte, rien entre les deux acquire : le chargement des classes (JVM froide) ne mange
        // pas l'attente.
        List<Taken> taken = new ArrayList<>();
        PacingGate.Lateness lateness = (late, slept) -> taken.add(new Taken(late, slept));
        long start = System.nanoTime();
        PacingGate gate = new PacingGate(20);
        boolean first = gate.acquire(lateness);
        boolean second = gate.acquire(lateness);
        long elapsed = System.nanoTime() - start;

        assertThat(first).isTrue();
        assertThat(second).isTrue();
        assertThat(elapsed).as("rythme inchange : attente du creneau").isGreaterThanOrEqualTo(45 * MS);
        assertThat(taken).hasSize(2);
        assertThat(taken.get(1).slept()).isTrue();
        assertThat(taken.get(1).lateNanos()).isBetween(0L, TimeUnit.SECONDS.toNanos(1));
    }

    @Test
    void withoutListener_unchanged() {
        AtomicLong clock = new AtomicLong(1_000_000_000L);
        PacingGate gate = PacingGate.adjustable(10, clock::get);
        assertThat(gate.acquire()).isTrue();
        assertThat(gate.acquire(null)).isTrue();
    }
}

package com.loadpilot.backend.service.monitoring;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Mesures V2 de LoadPilot lui-meme : CPU de la machine, temps en pause GC par intervalle, historique des lectures. */
class InjectorMeasuresTest {

    private static InjectorTrack.Sample sample(Double process, Double machine, Double gcPercent) {
        return new InjectorTrack.Sample(process, machine, 100, 4096, 40, gcPercent == null ? null : 10L, gcPercent);
    }

    @Test
    void gcPercent_shareOfTheInterval_roundedAndCapped() {
        assertThat(InjectorMonitor.gcPercent(100, TimeUnit.SECONDS.toNanos(2))).isEqualTo(5.0);
        assertThat(InjectorMonitor.gcPercent(1, TimeUnit.SECONDS.toNanos(3))).isEqualTo(0.0);
        assertThat(InjectorMonitor.gcPercent(37, TimeUnit.SECONDS.toNanos(1))).isEqualTo(3.7);
        assertThat(InjectorMonitor.gcPercent(5_000, TimeUnit.SECONDS.toNanos(2))).as("borne").isEqualTo(100.0);
        assertThat(InjectorMonitor.gcPercent(0, 0)).as("intervalle nul").isNull();
        assertThat(InjectorMonitor.gcPercent(-1, TimeUnit.SECONDS.toNanos(2))).as("non mesure").isNull();
    }

    @Test
    void gcPauseMillis_cumulative_neverDecreasing() {
        long first = InjectorMonitor.gcPauseMillis();
        System.gc();
        long second = InjectorMonitor.gcPauseMillis();
        assertThat(first).isGreaterThanOrEqualTo(-1);
        assertThat(second).isGreaterThanOrEqualTo(first);
    }

    @Test
    void track_keepsTheMaximumMachineCpuAndGc_withoutChangingTheProcessSaturation() {
        InjectorTrack track = new InjectorTrack(85);
        track.add(sample(40.0, 70.0, 1.5), 100);
        track.add(sample(50.0, 97.0, 12.0), 200);
        track.add(sample(45.0, null, null), 300);

        assertThat(track.machineCpuMaxPercent()).isEqualTo(97.0);
        assertThat(track.gcMaxPercent()).isEqualTo(12.0);
        // CPU de la machine a 97 % : la saturation de LoadPilot reste jugee sur son processus seul (V1).
        assertThat(track.overloaded()).isFalse();
        assertThat(track.warning()).isNull();
        assertThat(track.cpuMaxPercent()).isEqualTo(50.0);
    }

    @Test
    void readings_datedInOrder_andBounded() {
        InjectorTrack track = new InjectorTrack(85);
        for (int i = 0; i < InjectorTrack.MAX_READINGS + 10; i++) track.add(sample(10.0, 20.0, 0.0), i);

        assertThat(track.readingsSince(0)).hasSize(InjectorTrack.MAX_READINGS);
        assertThat(track.readingsSince(0).get(0).atNanos()).isEqualTo(10);
        assertThat(track.readingsSince(InjectorTrack.MAX_READINGS + 8)).extracting(InjectorTrack.Reading::atNanos)
                .containsExactly((long) InjectorTrack.MAX_READINGS + 8, (long) InjectorTrack.MAX_READINGS + 9);
        assertThat(track.samples()).isEqualTo(InjectorTrack.MAX_READINGS + 10);
    }

    @Test
    void existingSampleConstructor_hasNoGcMeasure() {
        InjectorTrack.Sample s = new InjectorTrack.Sample(40.0, 50.0, 100, 4096, 40);
        assertThat(s.gcMillis()).isNull();
        assertThat(s.gcPercent()).isNull();
        assertThat(s.withGc(15L, 0.8)).isEqualTo(new InjectorTrack.Sample(40.0, 50.0, 100, 4096, 40, 15L, 0.8));
    }

    @Test
    void session_recordsTheGcTimeOfEachInterval_fromTheSecondReading() throws Exception {
        InjectorMonitor monitor = new InjectorMonitor(85);
        InjectorTrack track = monitor.newTrack();
        InjectorMonitor.Session session = monitor.start(track, 1);
        // Premiere lecture du CPU parfois longue (plus d'une seconde sous Windows) : marge large.
        long until = System.currentTimeMillis() + 10_000;
        while (track.samples() < 2 && System.currentTimeMillis() < until) Thread.sleep(50);
        session.stop();

        assertThat(track.samples()).isGreaterThanOrEqualTo(2);
        List<InjectorTrack.Reading> readings = track.readingsSince(Long.MIN_VALUE);
        assertThat(readings.get(0).sample().gcMillis()).as("premiere lecture faite comme avant, sans temps en GC").isNull();
        if (InjectorMonitor.gcPauseMillis() >= 0) {
            InjectorTrack.Sample second = readings.get(1).sample();
            assertThat(second.gcMillis()).isNotNull().isGreaterThanOrEqualTo(0L);
            assertThat(second.gcPercent()).isBetween(0.0, 100.0);
        }
    }
}

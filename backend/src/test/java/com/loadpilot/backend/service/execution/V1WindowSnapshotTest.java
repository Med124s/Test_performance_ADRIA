package com.loadpilot.backend.service.execution;

import static org.assertj.core.api.Assertions.assertThat;

import com.loadpilot.backend.service.execution.BreakpointDetector.Criterion;
import com.loadpilot.backend.service.execution.V1WindowSnapshot.NotJudged;
import com.loadpilot.backend.service.execution.V1WindowSnapshot.Verdict;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Photographie passive des verdicts V1 (P2) : verdicts rendus par judge() seul, raison d'un non-jugement exacte. */
class V1WindowSnapshotTest {

    private static final int W = StressSettings.WINDOW_SECONDS;

    private static BreakpointDetector.WindowView view(long completed, Long p95, long refusals, double achievedRps, double offeredRps,
            boolean rising, boolean poolAtLimit, boolean poolBehind) {
        long requests = Math.min(completed, Math.round(achievedRps * W));
        long throttled = completed - requests;
        LiveStats.Window stats = new LiveStats.Window(requests, refusals, throttled, p95 == null ? 0 : completed,
                p95 == null ? 0 : p95 * completed, p95, refusals, 0, 0, 0, W);
        return new BreakpointDetector.WindowView(40, stats, offeredRps, rising, poolAtLimit, new LiveStats.LoadLevel(40, 3, offeredRps),
                poolBehind);
    }

    @Test
    void notJudgedReason_existsIfAndOnlyIf_judgeReturnsNull_onEveryCombination() {
        int combinations = 0;
        for (Long baselineP95 : Arrays.asList(null, 100L)) {
            BreakpointDetector detector = new BreakpointDetector(new BreakpointDetector.Baseline(baselineP95, 60, 2.0));
            for (long completed : new long[] {0, 19, 20, 60}) {
                for (Long p95 : Arrays.asList(null, 100L, 450L)) {
                    for (long refusals : new long[] {0, 1, 10}) {
                        for (double achieved : new double[] {2, 10, 30}) {
                            for (double offered : new double[] {1, 3.9, 4, 20, 50}) {
                                for (boolean rising : new boolean[] {true, false}) {
                                    for (boolean atLimit : new boolean[] {true, false}) {
                                        for (boolean behind : new boolean[] {true, false}) {
                                            if (refusals > completed) continue;
                                            BreakpointDetector.WindowView v = view(completed, p95, refusals, achieved, offered, rising,
                                                    atLimit, behind);
                                            for (Criterion c : Criterion.values()) {
                                                Boolean judged = detector.judge(c, v);
                                                NotJudged reason = V1WindowSnapshot.notJudgedReason(c, v, detector.baseline());
                                                assertThat(reason == null).as("%s %s", c, v).isEqualTo(judged != null);
                                                combinations++;
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        assertThat(combinations).isGreaterThan(10_000);
    }

    @Test
    void reasons_followTheOrderOfTheConditionsOfJudge() {
        BreakpointDetector.Baseline baseline = new BreakpointDetector.Baseline(100L, 60, 2.0);
        assertThat(V1WindowSnapshot.notJudgedReason(Criterion.RESPONSE_TIME, view(19, null, 0, 4, 20, true, false, false), baseline))
                .isEqualTo(NotJudged.TOO_FEW_RESPONSES);
        assertThat(V1WindowSnapshot.notJudgedReason(Criterion.RESPONSE_TIME, view(60, null, 0, 12, 20, true, false, false), baseline))
                .isEqualTo(NotJudged.NO_P95);
        assertThat(V1WindowSnapshot.notJudgedReason(Criterion.RESPONSE_TIME, view(60, 100L, 0, 12, 20, true, false, false),
                new BreakpointDetector.Baseline(null, 60, 2.0))).isEqualTo(NotJudged.NO_BASELINE_P95);
        assertThat(V1WindowSnapshot.notJudgedReason(Criterion.THROUGHPUT, view(60, 100L, 0, 12, 20, false, true, true), baseline))
                .isEqualTo(NotJudged.RAMP_NOT_RISING);
        assertThat(V1WindowSnapshot.notJudgedReason(Criterion.THROUGHPUT, view(60, 100L, 0, 12, 20, true, true, true), baseline))
                .isEqualTo(NotJudged.POOL_AT_LIMIT);
        assertThat(V1WindowSnapshot.notJudgedReason(Criterion.THROUGHPUT, view(60, 100L, 0, 12, 20, true, false, true), baseline))
                .isEqualTo(NotJudged.POOL_BEHIND);
        assertThat(V1WindowSnapshot.notJudgedReason(Criterion.THROUGHPUT, view(60, 100L, 0, 12, 3.9, true, false, false), baseline))
                .isEqualTo(NotJudged.OFFER_TOO_LOW);
    }

    @Test
    void snapshot_carriesTheVerdictsOfJudge_theStreaksAfterTheWindow_andTheExactInputs() {
        BreakpointDetector detector = new BreakpointDetector(new BreakpointDetector.Baseline(100L, 60, 2.0));
        RunningExecutionHandle handle = new RunningExecutionHandle();
        java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong(1_000_000_000L);
        LiveStats live = StressTestSupport.liveStats(handle, clock::get);
        StressRamp ramp = StressTestSupport.ramp(handle, live, clock::get, 200, 500);

        List<V1WindowSnapshot> snapshots = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            // P95 450 ms (> 3 x 100 et > 100 + 200), 2 refus sur 60, debit 12 pour 20 offerts : temps de reponse et debit anormaux.
            BreakpointDetector.WindowView v = view(60, 450L, 2, 12, 20, true, false, false);
            BreakpointDetector.WindowView shifted = new BreakpointDetector.WindowView(40 + i * W, v.stats(), v.offeredRps(), v.rising(),
                    v.poolAtLimit(), v.loadAtStart(), v.poolBehind());
            detector.onWindow(shifted);
            snapshots.add(V1WindowSnapshot.of(detector, shifted, ramp, 45 + i * W));
        }
        V1WindowSnapshot last = snapshots.get(2);
        assertThat(last.responseTime()).isEqualTo(Verdict.TRUE);
        assertThat(last.refusals()).isEqualTo(Verdict.FALSE);
        assertThat(last.throughput()).isEqualTo(Verdict.TRUE);
        assertThat(snapshots).extracting(V1WindowSnapshot::responseTimeStreak).containsExactly(1, 2, 3);
        assertThat(snapshots).extracting(V1WindowSnapshot::refusalsStreak).containsExactly(0, 0, 0);
        assertThat(last.responseTimeReason()).isNull();
        assertThat(last.p95Ms()).isEqualTo(450L);
        assertThat(last.completed()).isEqualTo(60);
        assertThat(last.throughputRps()).isEqualTo(12.0);
        assertThat(last.refusalPercent()).isEqualTo(2 * 100.0 / 60);
        assertThat(last.offeredRps()).isEqualTo(20.0);
        assertThat(last.baselineP95Ms()).isEqualTo(100L);
        assertThat(last.phase()).isEqualTo(V1WindowSnapshot.Phase.RAMP);
        assertThat(last.limit()).isNull();
        assertThat(last.startSecond()).isEqualTo(50);
        assertThat(last.endSecond()).isEqualTo(55);
        assertThat(last.judgedAtSecond()).isEqualTo(55);
    }

    @Test
    void phase_whenTheRampHolds_isHoldWithItsLimit() {
        RunningExecutionHandle handle = new RunningExecutionHandle();
        java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong(1_000_000_000L);
        LiveStats live = StressTestSupport.liveStats(handle, clock::get);
        StressRamp ramp = StressTestSupport.ramp(handle, live, clock::get, 200, 3);
        StressTestSupport.tick(ramp, 41);
        assertThat(ramp.holding()).isEqualTo(StressRamp.Limit.TARGET_RPS);

        BreakpointDetector detector = new BreakpointDetector(new BreakpointDetector.Baseline(100L, 60, 2.0));
        BreakpointDetector.WindowView v = view(60, 120L, 0, 3, 3, ramp.rising(), ramp.poolAtLimit(), false);
        detector.onWindow(v);
        V1WindowSnapshot snapshot = V1WindowSnapshot.of(detector, v, ramp, 46);
        assertThat(snapshot.phase()).isEqualTo(V1WindowSnapshot.Phase.HOLD);
        assertThat(snapshot.limit()).isEqualTo(StressRamp.Limit.TARGET_RPS);
        assertThat(snapshot.throughput()).isEqualTo(Verdict.NOT_JUDGED);
        assertThat(snapshot.throughputReason()).isEqualTo(NotJudged.RAMP_NOT_RISING);
    }
}

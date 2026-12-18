package com.loadpilot.backend.service.execution;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Classes de +5 % des mesures V2, et classes de +15 % de la V1 strictement inchangees. */
class LatencyHistogramFineTest {

    private static final LatencyHistogram.Scale FINE = LatencyHistogram.FINE;

    /** Classe d'un temps avec la formule d'avant P1 (+15 %), recopiee telle quelle. */
    private static int v1BucketOf(long ms) {
        if (ms <= 1) return 0;
        int bucket = (int) Math.ceil(Math.log(Math.min(ms, 600_000)) / Math.log(1.15));
        while ((long) Math.floor(Math.pow(1.15, bucket)) < Math.min(ms, 600_000)) bucket++;
        return bucket;
    }

    @Test
    void v1Classes_areUnchanged() {
        assertThat(LatencyHistogram.GROWTH).isEqualTo(1.15);
        assertThat(LatencyHistogram.BUCKETS).isEqualTo(v1BucketOf(600_000) + 1);
        for (long ms = 0; ms <= 700_000; ms += ms < 20_000 ? 1 : 997) {
            assertThat(LatencyHistogram.bucketOf(ms)).as("ms=%d", ms).isEqualTo(v1BucketOf(ms));
        }
    }

    @Test
    void everyTime_fallsInAFineClassWhoseUpperBoundCoversItWithin5Percent() {
        for (long ms = 0; ms <= 20_000; ms++) {
            long upper = FINE.upperBoundMs(FINE.bucketOf(ms));
            assertThat(upper).as("ms=%d", ms).isGreaterThanOrEqualTo(ms).isLessThanOrEqualTo(Math.max(1, (long) (ms * 1.05)));
        }
        assertThat(FINE.bucketOf(LatencyHistogram.MAX_MS * 10)).isEqualTo(FINE.buckets() - 1);
    }

    @Test
    void memory_aboutFourTimesTheV1Classes_lessThan340KbPerExecution() {
        assertThat(FINE.buckets()).isEqualTo(274);
        long bytesPerExecution = (long) FINE.buckets() * Integer.BYTES * (LiveStats.MAX_WINDOW_SECONDS + 1);
        assertThat(bytesPerExecution).isLessThan(340_000);
    }

    @Test
    void p95AndP99_within5Percent() {
        long[] counts = new long[FINE.buckets()];
        for (long ms = 1; ms <= 1_000; ms++) counts[FINE.bucketOf(ms)]++;

        assertThat(FINE.percentile(counts, 95)).isBetween(950L, 998L);
        assertThat(FINE.percentile(counts, 99)).isBetween(990L, 1_040L);
        assertThat(FINE.percentile(new long[FINE.buckets()], 99)).isNull();
    }
}

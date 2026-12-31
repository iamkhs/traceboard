package io.github.iamkhs.traceboard.metrics;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TraceboardRequestMetricsTest {

    @Test
    void emptySnapshotReturnsZeros() {
        TraceboardRequestMetrics metrics = new TraceboardRequestMetrics();
        Map<String, Object> snap = metrics.snapshot(500L);

        assertEquals(0L, snap.get("total"));
        assertEquals(0L, snap.get("p50Ms"));
        assertEquals(0L, snap.get("p95Ms"));
        assertEquals(0L, snap.get("p99Ms"));
        assertEquals(0L, snap.get("maxDurationMs"));
        assertEquals(Boolean.FALSE, snap.get("sampled"));
    }

    @Test
    void computesPercentilesStatusGroupsAndSlowCounts() {
        TraceboardRequestMetrics metrics = new TraceboardRequestMetrics();
        // 90 fast 2xx requests (8 ms)
        for (int i = 0; i < 90; i++) {
            metrics.record(200, 8L, false);
        }
        // 7 medium 4xx requests (80 ms)
        for (int i = 0; i < 7; i++) {
            metrics.record(404, 80L, false);
        }
        // 3 slow 5xx requests (720 ms)
        for (int i = 0; i < 3; i++) {
            metrics.record(500, 720L, true);
        }

        Map<String, Object> snap = metrics.snapshot(500L);
        assertEquals(100L, snap.get("total"));
        assertEquals(90L, snap.get("requests2xx"));
        assertEquals(7L, snap.get("requests4xx"));
        assertEquals(3L, snap.get("requests5xx"));
        assertEquals(3L, snap.get("slowCount"));
        assertEquals(720L, snap.get("maxDurationMs"));
        assertEquals(10L, snap.get("p50Ms"));
        assertEquals(100L, snap.get("p95Ms"));
        assertTrue((Long) snap.get("p99Ms") >= 500L && (Long) snap.get("p99Ms") <= 720L);
    }
}

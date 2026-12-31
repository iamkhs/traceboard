package io.github.iamkhs.traceboard.metrics;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * Lock-free, fixed-memory in-process HTTP request metrics and latency histogram (P50/P95/P99).
 * Uses ~300 bytes of memory regardless of traffic volume and adds zero external dependencies.
 */
public class TraceboardRequestMetrics {

    private static final long[] BUCKET_BOUNDS_MS = {
            5L, 10L, 25L, 50L, 100L, 250L, 500L, 1_000L, 2_500L, 5_000L, Long.MAX_VALUE
    };

    private final LongAdder[] buckets = new LongAdder[BUCKET_BOUNDS_MS.length];
    private final LongAdder totalRequests = new LongAdder();
    private final LongAdder requests2xx = new LongAdder();
    private final LongAdder requests3xx = new LongAdder();
    private final LongAdder requests4xx = new LongAdder();
    private final LongAdder requests5xx = new LongAdder();
    private final LongAdder slowRequests = new LongAdder();
    private final LongAdder totalDurationMs = new LongAdder();
    private final AtomicLong maxDurationMs = new AtomicLong(0L);

    public TraceboardRequestMetrics() {
        for (int i = 0; i < buckets.length; i++) {
            buckets[i] = new LongAdder();
        }
    }

    public void record(int httpStatus, long durationMs, boolean slow) {
        long safeDuration = Math.max(0L, durationMs);
        totalRequests.increment();
        totalDurationMs.add(safeDuration);
        maxDurationMs.accumulateAndGet(safeDuration, Math::max);
        if (slow) {
            slowRequests.increment();
        }
        switch (httpStatus / 100) {
            case 2 -> requests2xx.increment();
            case 3 -> requests3xx.increment();
            case 4 -> requests4xx.increment();
            case 5 -> requests5xx.increment();
            default -> {
            }
        }
        buckets[bucketIndex(safeDuration)].increment();
    }

    public long getTotalRequests() {
        return totalRequests.sum();
    }

    public Map<String, Object> snapshot(long slowThresholdMs) {
        long[] counts = new long[buckets.length];
        long total = 0L;
        for (int i = 0; i < buckets.length; i++) {
            counts[i] = buckets[i].sum();
            total += counts[i];
        }
        long maxMs = maxDurationMs.get();
        long sumMs = totalDurationMs.sum();
        long avgMs = total > 0L ? Math.round((double) sumMs / total) : 0L;

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("total", total);
        stats.put("requests2xx", requests2xx.sum());
        stats.put("requests3xx", requests3xx.sum());
        stats.put("requests4xx", requests4xx.sum());
        stats.put("requests5xx", requests5xx.sum());
        stats.put("avgDurationMs", avgMs);
        stats.put("maxDurationMs", maxMs);
        stats.put("p50Ms", percentile(counts, total, 0.50, maxMs));
        stats.put("p95Ms", percentile(counts, total, 0.95, maxMs));
        stats.put("p99Ms", percentile(counts, total, 0.99, maxMs));
        stats.put("slowCount", slowRequests.sum());
        stats.put("slowThresholdMs", slowThresholdMs);
        stats.put("sampled", false);
        return stats;
    }

    private static int bucketIndex(long durationMs) {
        for (int i = 0; i < BUCKET_BOUNDS_MS.length - 1; i++) {
            if (durationMs <= BUCKET_BOUNDS_MS[i]) {
                return i;
            }
        }
        return BUCKET_BOUNDS_MS.length - 1;
    }

    private static long percentile(long[] counts, long total, double q, long maxObservedMs) {
        if (total <= 0L) {
            return 0L;
        }
        long target = Math.max(1L, (long) Math.ceil(total * q));
        long cumulative = 0L;
        for (int i = 0; i < counts.length; i++) {
            cumulative += counts[i];
            if (cumulative >= target) {
                long bound = BUCKET_BOUNDS_MS[i];
                return bound == Long.MAX_VALUE ? maxObservedMs : Math.min(bound, maxObservedMs);
            }
        }
        return maxObservedMs;
    }
}

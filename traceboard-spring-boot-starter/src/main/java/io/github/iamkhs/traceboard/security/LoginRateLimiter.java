package io.github.iamkhs.traceboard.security;

import io.github.iamkhs.traceboard.TraceboardProperties;

import java.util.Deque;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Bounded, self-pruning per-IP sliding-window login rate limiter.
 * Protects against brute-force login attempts without unbounded memory growth.
 */
public class LoginRateLimiter {

    private final int maxAttempts;
    private final long windowMs;
    private final int maxTrackedClients;
    private final Map<String, Deque<Long>> failedAttemptsByIp = new ConcurrentHashMap<>();
    private final AtomicLong lastSweepMs = new AtomicLong(0L);

    public LoginRateLimiter(TraceboardProperties.RateLimit config) {
        this(
                config != null ? config.getMaxAttempts() : 5,
                config != null ? config.getWindowSeconds() * 1000L : 300_000L,
                config != null ? config.getMaxTrackedClients() : 10_000
        );
    }

    public LoginRateLimiter(int maxAttempts, long windowMs, int maxTrackedClients) {
        this.maxAttempts = Math.max(1, maxAttempts);
        this.windowMs = Math.max(1_000L, windowMs);
        this.maxTrackedClients = Math.max(16, maxTrackedClients);
    }

    public boolean isRateLimited(String clientIp) {
        return isRateLimited(clientIp, System.currentTimeMillis());
    }

    boolean isRateLimited(String clientIp, long nowMs) {
        String key = normalizeIp(clientIp);
        Deque<Long> deque = failedAttemptsByIp.get(key);
        if (deque == null) {
            return false;
        }
        pruneOldAttempts(deque, nowMs);
        if (deque.isEmpty()) {
            failedAttemptsByIp.remove(key, deque);
            return false;
        }
        return deque.size() >= maxAttempts;
    }

    public void recordFailure(String clientIp) {
        recordFailure(clientIp, System.currentTimeMillis());
    }

    void recordFailure(String clientIp, long nowMs) {
        String key = normalizeIp(clientIp);
        maybeSweep(nowMs);
        Deque<Long> deque = failedAttemptsByIp.computeIfAbsent(key, k -> new ConcurrentLinkedDeque<>());
        pruneOldAttempts(deque, nowMs);
        deque.addLast(nowMs);
        enforceMaxClients(nowMs);
    }

    public void clear(String clientIp) {
        failedAttemptsByIp.remove(normalizeIp(clientIp));
    }

    int trackedClientCount() {
        return failedAttemptsByIp.size();
    }

    private void maybeSweep(long nowMs) {
        long prev = lastSweepMs.get();
        if (nowMs - prev >= windowMs && lastSweepMs.compareAndSet(prev, nowMs)) {
            sweepExpired(nowMs);
        }
    }

    private void enforceMaxClients(long nowMs) {
        if (failedAttemptsByIp.size() <= maxTrackedClients) {
            return;
        }
        sweepExpired(nowMs);
        int excess = failedAttemptsByIp.size() - maxTrackedClients;
        if (excess <= 0) {
            return;
        }
        Iterator<String> it = failedAttemptsByIp.keySet().iterator();
        while (excess > 0 && it.hasNext()) {
            it.next();
            it.remove();
            excess--;
        }
    }

    private void sweepExpired(long nowMs) {
        for (Map.Entry<String, Deque<Long>> entry : failedAttemptsByIp.entrySet()) {
            Deque<Long> deque = entry.getValue();
            pruneOldAttempts(deque, nowMs);
            if (deque.isEmpty()) {
                failedAttemptsByIp.remove(entry.getKey(), deque);
            }
        }
    }

    private void pruneOldAttempts(Deque<Long> deque, long nowMs) {
        while (!deque.isEmpty()) {
            Long first = deque.peekFirst();
            if (first == null || nowMs - first > windowMs) {
                deque.pollFirst();
            } else {
                break;
            }
        }
    }

    private static String normalizeIp(String ip) {
        return (ip == null || ip.isBlank()) ? "unknown" : ip.trim();
    }
}

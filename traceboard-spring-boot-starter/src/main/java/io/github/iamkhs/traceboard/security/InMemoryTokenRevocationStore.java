package io.github.iamkhs.traceboard.security;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Default single-instance in-memory {@link TokenRevocationStore}.
 */
public class InMemoryTokenRevocationStore implements TokenRevocationStore {

    private final Map<String, Long> revokedTokens = new ConcurrentHashMap<>();

    @Override
    public void revoke(String jti, Instant expiresAt) {
        if (jti == null || jti.isBlank() || expiresAt == null) {
            return;
        }
        long nowSec = Instant.now().getEpochSecond();
        pruneExpired(nowSec);
        revokedTokens.put(jti, expiresAt.getEpochSecond());
    }

    @Override
    public boolean isRevoked(String jti) {
        if (jti == null || jti.isBlank()) {
            return false;
        }
        Long exp = revokedTokens.get(jti);
        if (exp == null) {
            return false;
        }
        if (exp <= Instant.now().getEpochSecond()) {
            revokedTokens.remove(jti);
            return false;
        }
        return true;
    }

    private void pruneExpired(long nowSec) {
        revokedTokens.entrySet().removeIf(e -> e.getValue() <= nowSec);
    }
}

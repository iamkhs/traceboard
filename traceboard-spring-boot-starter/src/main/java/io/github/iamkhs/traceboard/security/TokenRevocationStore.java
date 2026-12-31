package io.github.iamkhs.traceboard.security;

import java.time.Instant;

/**
 * Abstraction for storing revoked Traceboard JWT IDs ({@code jti}) until they naturally expire.
 * <p>
 * The default {@link InMemoryTokenRevocationStore} works for single-instance deployments.
 * Multi-instance deployments can register a custom bean backed by Redis, JDBC, or another shared store.
 */
public interface TokenRevocationStore {

    void revoke(String jti, Instant expiresAt);

    boolean isRevoked(String jti);
}

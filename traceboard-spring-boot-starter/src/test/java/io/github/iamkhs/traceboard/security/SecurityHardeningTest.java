package io.github.iamkhs.traceboard.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecurityHardeningTest {

    @Test
    void loginRateLimiterEnforcesWindowAndBoundedCapacity() {
        LoginRateLimiter limiter = new LoginRateLimiter(3, 60_000L, 16);
        long t0 = 1_000_000L;

        limiter.recordFailure("1.1.1.1", t0);
        limiter.recordFailure("1.1.1.1", t0 + 1_000L);
        assertFalse(limiter.isRateLimited("1.1.1.1", t0 + 2_000L));
        limiter.recordFailure("1.1.1.1", t0 + 2_000L);
        assertTrue(limiter.isRateLimited("1.1.1.1", t0 + 3_000L));

        // Window expires
        assertFalse(limiter.isRateLimited("1.1.1.1", t0 + 70_000L));

        // Bounded capacity prevents unbounded map growth under IP rotation
        for (int i = 0; i < 40; i++) {
            limiter.recordFailure("10.0.0." + i, t0 + 70_000L);
        }
        assertTrue(limiter.trackedClientCount() <= 16);
    }

    @Test
    void trustedProxyResolverIgnoresSpoofedHeadersByDefault() {
        TrustedProxyResolver defaultResolver = new TrustedProxyResolver(List.of());
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setRemoteAddr("203.0.113.5");
        req.addHeader("X-Forwarded-For", "198.51.100.99");

        assertEquals("203.0.113.5", defaultResolver.resolveClientIp(req));
    }

    @Test
    void trustedProxyResolverHonorsForwardedHeaderForTrustedCidr() {
        TrustedProxyResolver resolver = new TrustedProxyResolver(List.of("127.0.0.1", "10.0.0.0/8"));

        MockHttpServletRequest proxied = new MockHttpServletRequest();
        proxied.setRemoteAddr("10.12.34.56");
        proxied.addHeader("X-Forwarded-For", "198.51.100.42, 10.12.34.56");
        assertEquals("198.51.100.42", resolver.resolveClientIp(proxied));

        MockHttpServletRequest direct = new MockHttpServletRequest();
        direct.setRemoteAddr("203.0.113.9");
        direct.addHeader("X-Forwarded-For", "198.51.100.42");
        assertEquals("203.0.113.9", resolver.resolveClientIp(direct));
    }
}

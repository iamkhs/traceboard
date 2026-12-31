package io.github.iamkhs.traceboard.security;

import io.github.iamkhs.traceboard.TraceboardProperties;
import io.github.iamkhs.traceboard.tracing.TraceboardRequestFilter;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecurityHardeningTest {

    @Test
    void authFilterEnforcesDenyByDefaultAndBlocksPathTricks() throws Exception {
        TraceboardProperties props = new TraceboardProperties();
        props.getAuth().setPassword("strong-pass");
        TraceboardTokenService tokenService = new TraceboardTokenService(props);
        TraceboardAuthFilter filter = new TraceboardAuthFilter(props, tokenService);

        // Suspicious path sequences rejected with 400 (including matrix variable directly on basePath)
        for (String badUri : List.of(
                "/traceboard;x=1/api/summary",
                "/traceboard//api/summary",
                "/traceboard/api;v=1/summary",
                "/traceboard/api/../api/summary",
                "/traceboard/api/%2e%2e/summary"
        )) {
            MockHttpServletRequest req = new MockHttpServletRequest("GET", badUri);
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req, res, new MockFilterChain());
            assertEquals(400, res.getStatus(), "Expected 400 for " + badUri);
        }

        // Valid API call sets Cache-Control: no-store
        TraceboardTokenService.IssuedToken issued = tokenService.issueToken("traceboard");
        MockHttpServletRequest apiReq = new MockHttpServletRequest("GET", "/traceboard/api/summary");
        apiReq.addHeader(TraceboardAuthFilter.TOKEN_HEADER, issued.token());
        MockHttpServletResponse apiRes = new MockHttpServletResponse();
        filter.doFilter(apiReq, apiRes, new MockFilterChain());
        assertEquals(200, apiRes.getStatus());
        assertEquals("no-store", apiRes.getHeader("Cache-Control"));
        assertEquals("nosniff", apiRes.getHeader("X-Content-Type-Options"));

        // Unknown path under /traceboard denied by default without token
        MockHttpServletRequest unknownReq = new MockHttpServletRequest("GET", "/traceboard/internal/secret");
        MockHttpServletResponse unknownRes = new MockHttpServletResponse();
        filter.doFilter(unknownReq, unknownRes, new MockFilterChain());
        assertEquals(401, unknownRes.getStatus());

        // Oversized token rejected immediately
        assertNull(tokenService.verifyToken("a".repeat(TraceboardTokenService.MAX_TOKEN_LENGTH + 10)));
        assertFalse(tokenService.verifyCredentials("ops", "x".repeat(TraceboardTokenService.MAX_CREDENTIAL_LENGTH + 1)));

        // X-Tenant-Id sanitization caps length and strips unsafe chars
        String dirty = "acme/prod\r\nINJECT-" + "z".repeat(100);
        String clean = TraceboardRequestFilter.sanitizeHeaderToken(dirty);
        assertEquals(64, clean.length());
        assertFalse(clean.contains("\n") || clean.contains("/"));
    }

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

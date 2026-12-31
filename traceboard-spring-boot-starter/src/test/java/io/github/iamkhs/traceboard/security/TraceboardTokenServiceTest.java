package io.github.iamkhs.traceboard.security;

import io.github.iamkhs.traceboard.TraceboardProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TraceboardTokenServiceTest {

    @Test
    void supportsIssueVerifyRevokeAndRateLimiting() {
        TraceboardProperties props = new TraceboardProperties();
        props.getAuth().setUsername("ops");
        props.getAuth().setPassword("s3cr3t");
        props.getAuth().setSecret("unit-test-secret-key-with-plenty-of-entropy-123456");

        TraceboardTokenService svc = new TraceboardTokenService(props);
        assertTrue(svc.verifyCredentials("ops", "s3cr3t"));
        assertFalse(svc.verifyCredentials("ops", "wrong"));

        TraceboardTokenService.IssuedToken issued = svc.issueToken("ops");
        TraceboardTokenService.VerifiedToken verified = svc.verifyToken(issued.token());
        assertNotNull(verified);
        assertEquals("ops", verified.username());

        svc.revoke(issued.token());
        assertNull(svc.verifyToken(issued.token()));

        for (int i = 0; i < 5; i++) {
            assertFalse(svc.isRateLimited("10.0.0.9"));
            svc.recordLoginFailure("10.0.0.9");
        }
        assertTrue(svc.isRateLimited("10.0.0.9"));
        svc.clearLoginFailures("10.0.0.9");
        assertFalse(svc.isRateLimited("10.0.0.9"));
    }

    @Test
    void verifiesBcryptPasswordHashes() {
        TraceboardProperties props = new TraceboardProperties();
        props.getAuth().setUsername("ops");
        props.getAuth().setPassword(new BCryptPasswordEncoder().encode("strong-pass"));

        TraceboardTokenService svc = new TraceboardTokenService(props);
        assertTrue(svc.verifyCredentials("ops", "strong-pass"));
        assertFalse(svc.verifyCredentials("ops", "wrong-pass"));
    }

    @Test
    void rejectsShortSigningSecret() {
        TraceboardProperties props = new TraceboardProperties();
        props.getAuth().setPassword("strong-pass");
        props.getAuth().setSecret("too-short-secret");

        assertThrows(IllegalArgumentException.class, () -> new TraceboardTokenService(props));
    }

    @Test
    void blocksDefaultCredentialsInProductionProfileUnlessAllowed() {
        TraceboardProperties props = new TraceboardProperties();
        MockEnvironment prodEnv = new MockEnvironment().withProperty("spring.profiles.active", "prod");
        prodEnv.setActiveProfiles("prod");

        assertThrows(IllegalStateException.class, () ->
                new TraceboardTokenService(props, new InMemoryTokenRevocationStore(),
                        new LoginRateLimiter(props.getSecurity().getRateLimit()), prodEnv));

        props.getAuth().setAllowDefaultCredentials(true);
        assertNotNull(new TraceboardTokenService(props, new InMemoryTokenRevocationStore(),
                new LoginRateLimiter(props.getSecurity().getRateLimit()), prodEnv));
    }

    @Test
    void delegatesToCustomTokenRevocationStore() {
        Set<String> revoked = new HashSet<>();
        TokenRevocationStore customStore = new TokenRevocationStore() {
            @Override
            public void revoke(String jti, Instant expiresAt) {
                revoked.add(jti);
            }

            @Override
            public boolean isRevoked(String jti) {
                return revoked.contains(jti);
            }
        };

        TraceboardProperties props = new TraceboardProperties();
        props.getAuth().setPassword("custom-pass");
        TraceboardTokenService svc = new TraceboardTokenService(
                props, customStore, new LoginRateLimiter(props.getSecurity().getRateLimit()), null);

        TraceboardTokenService.IssuedToken issued = svc.issueToken("ops");
        assertNotNull(svc.verifyToken(issued.token()));
        svc.revoke(issued.token());
        assertEquals(1, revoked.size());
        assertNull(svc.verifyToken(issued.token()));
    }
}

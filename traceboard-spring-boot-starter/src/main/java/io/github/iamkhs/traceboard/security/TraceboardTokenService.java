package io.github.iamkhs.traceboard.security;

import io.github.iamkhs.traceboard.TraceboardProperties;
import io.github.iamkhs.traceboard.json.SimpleJson;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Self-contained HMAC-SHA256 token signer/verifier with pluggable {@code jti} revocation
 * and bounded per-IP brute-force rate limiting. Zero dependency on host JWT encoders or user tables.
 */
public class TraceboardTokenService {

    public static final int MIN_SECRET_BYTES = 32;
    public static final int MAX_TOKEN_LENGTH = 4096;
    public static final int MAX_CREDENTIAL_LENGTH = 256;

    private static final Logger log = LoggerFactory.getLogger(TraceboardTokenService.class);
    private static final String HMAC_ALG = "HmacSHA256";

    private final TraceboardProperties properties;
    private final byte[] signingKey;
    private final TokenRevocationStore revocationStore;
    private final LoginRateLimiter rateLimiter;

    public TraceboardTokenService(TraceboardProperties properties) {
        this(properties, new InMemoryTokenRevocationStore(),
                new LoginRateLimiter(properties.getSecurity().getRateLimit()), null);
    }

    public TraceboardTokenService(
            TraceboardProperties properties,
            TokenRevocationStore revocationStore,
            LoginRateLimiter rateLimiter,
            Environment environment
    ) {
        this.properties = properties;
        this.revocationStore = revocationStore != null ? revocationStore : new InMemoryTokenRevocationStore();
        this.rateLimiter = rateLimiter != null
                ? rateLimiter
                : new LoginRateLimiter(properties.getSecurity().getRateLimit());

        validateCredentials(properties, environment);

        String configuredSecret = properties.getAuth().getSecret();
        if (configuredSecret != null && !configuredSecret.isBlank()) {
            byte[] keyBytes = configuredSecret.getBytes(StandardCharsets.UTF_8);
            if (keyBytes.length < MIN_SECRET_BYTES) {
                throw new IllegalArgumentException(
                        "traceboard.auth.secret must be at least " + MIN_SECRET_BYTES
                                + " UTF-8 bytes long (got " + keyBytes.length + " bytes).");
            }
            this.signingKey = keyBytes;
        } else {
            byte[] random = new byte[MIN_SECRET_BYTES];
            new SecureRandom().nextBytes(random);
            this.signingKey = random;
        }
    }

    private static void validateCredentials(TraceboardProperties properties, Environment environment) {
        String configuredPassword = properties.getAuth().getPassword();
        if (!TraceboardProperties.DEFAULT_PASSWORD.equals(configuredPassword)) {
            return;
        }
        boolean prodProfileActive = isProductionProfile(environment);
        if (prodProfileActive && !properties.getAuth().isAllowDefaultCredentials()) {
            throw new IllegalStateException(
                    "Traceboard is configured with the default password ('change-me-in-prod') while a production profile is active. "
                            + "Set traceboard.auth.password (or TRACEBOARD_AUTH_PASSWORD) to a strong password/BCrypt hash, "
                            + "or explicitly set traceboard.auth.allow-default-credentials=true to override.");
        }
        log.warn("Traceboard is using the default password ('change-me-in-prod'). "
                + "Configure traceboard.auth.password before deploying to shared or production environments.");
    }

    private static boolean isProductionProfile(Environment environment) {
        if (environment == null) {
            return false;
        }
        for (String profile : environment.getActiveProfiles()) {
            if (profile == null) {
                continue;
            }
            String lower = profile.trim().toLowerCase(Locale.ENGLISH);
            if ("prod".equals(lower) || "production".equals(lower)) {
                return true;
            }
        }
        return false;
    }

    public boolean isRateLimited(String clientIp) {
        return rateLimiter.isRateLimited(clientIp);
    }

    public void recordLoginFailure(String clientIp) {
        rateLimiter.recordFailure(clientIp);
    }

    public void clearLoginFailures(String clientIp) {
        rateLimiter.clear(clientIp);
    }

    public boolean verifyCredentials(String username, String password) {
        if (username == null || password == null
                || username.length() > MAX_CREDENTIAL_LENGTH
                || password.length() > MAX_CREDENTIAL_LENGTH) {
            return false;
        }
        String expectedUser = properties.getAuth().getUsername();
        String expectedPass = properties.getAuth().getPassword();
        if (expectedUser == null || expectedPass == null) {
            return false;
        }
        boolean userMatches = constantTimeEquals(expectedUser, username.trim());
        boolean passMatches = matchesPassword(expectedPass, password);
        return userMatches && passMatches;
    }

    public IssuedToken issueToken(String username) {
        long ttlMinutes = Math.max(1L, properties.getAuth().getTokenTtlMinutes());
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(ttlMinutes * 60L);
        String jti = UUID.randomUUID().toString();

        String headerJson = "{\"alg\":\"HS256\",\"typ\":\"JWT\"}";
        String payloadJson = "{\"sub\":\"" + SimpleJson.escape(username)
                + "\",\"username\":\"" + SimpleJson.escape(username)
                + "\",\"role\":\"TRACEBOARD\""
                + ",\"jti\":\"" + jti
                + "\",\"iat\":" + now.getEpochSecond()
                + ",\"exp\":" + expiresAt.getEpochSecond() + "}";

        String encodedHeader = base64Url(headerJson.getBytes(StandardCharsets.UTF_8));
        String encodedPayload = base64Url(payloadJson.getBytes(StandardCharsets.UTF_8));
        String signingInput = encodedHeader + "." + encodedPayload;
        String signature = base64Url(hmacSha256(signingInput));
        return new IssuedToken(signingInput + "." + signature, expiresAt);
    }

    public VerifiedToken verifyToken(String token) {
        if (token == null || token.isBlank() || token.length() > MAX_TOKEN_LENGTH) {
            return null;
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3) {
            return null;
        }
        String signingInput = parts[0] + "." + parts[1];
        byte[] expectedSig = hmacSha256(signingInput);
        byte[] actualSig;
        try {
            actualSig = Base64.getUrlDecoder().decode(parts[2]);
        } catch (IllegalArgumentException ex) {
            return null;
        }
        if (!MessageDigest.isEqual(expectedSig, actualSig)) {
            return null;
        }

        String payloadJson;
        try {
            payloadJson = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            return null;
        }
        Map<String, Object> claims = SimpleJson.parseObject(payloadJson);
        if (claims == null) {
            return null;
        }
        Object expObj = claims.get("exp");
        if (!(expObj instanceof Number expNum)) {
            return null;
        }
        long expSec = expNum.longValue();
        long nowSec = Instant.now().getEpochSecond();
        if (expSec <= nowSec) {
            return null;
        }
        String jti = claims.get("jti") instanceof String s ? s : "";
        if (jti.isEmpty() || revocationStore.isRevoked(jti)) {
            return null;
        }
        String username = claims.get("username") instanceof String s ? s : String.valueOf(claims.getOrDefault("sub", "ops"));
        return new VerifiedToken(username, jti, Instant.ofEpochSecond(expSec));
    }

    public void revoke(String token) {
        VerifiedToken verified = verifyToken(token);
        if (verified != null) {
            revocationStore.revoke(verified.jti(), verified.expiresAt());
        }
    }

    private boolean matchesPassword(String configured, String supplied) {
        if (isBcryptHash(configured)) {
            return verifyBcryptReflective(supplied, configured);
        }
        return constantTimeEquals(configured, supplied);
    }

    private static boolean isBcryptHash(String value) {
        return value.startsWith("$2a$") || value.startsWith("$2b$") || value.startsWith("$2y$");
    }

    private static boolean verifyBcryptReflective(String rawPassword, String encodedHash) {
        try {
            Class<?> cls = Class.forName("org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder");
            Object encoder = cls.getDeclaredConstructor().newInstance();
            Method matches = cls.getMethod("matches", CharSequence.class, String.class);
            return Boolean.TRUE.equals(matches.invoke(encoder, rawPassword, encodedHash));
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(
                    "BCrypt password hash configured for traceboard.auth.password, but spring-security-crypto is not on the classpath.", ex);
        }
    }

    private byte[] hmacSha256(String input) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALG);
            mac.init(new SecretKeySpec(signingKey, HMAC_ALG));
            return mac.doFinal(input.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to sign Traceboard token", ex);
        }
    }

    private static String base64Url(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(
                a.getBytes(StandardCharsets.UTF_8),
                b.getBytes(StandardCharsets.UTF_8)
        );
    }

    public record IssuedToken(String token, Instant expiresAt) {
    }

    public record VerifiedToken(String username, String jti, Instant expiresAt) {
    }
}

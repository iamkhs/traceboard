package io.github.iamkhs.traceboard.security;

import io.github.iamkhs.traceboard.TraceboardProperties;
import io.github.iamkhs.traceboard.json.SimpleJson;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Deque;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * Self-contained HMAC-SHA256 token signer/verifier with server-side {@code jti} revocation
 * and per-IP brute-force rate limiting. Zero dependency on host JWT encoders or user tables.
 */
public class TraceboardTokenService {

    private static final String HMAC_ALG = "HmacSHA256";
    private static final int MAX_FAILED_ATTEMPTS = 5;
    private static final long FAILURE_WINDOW_MS = 5 * 60 * 1000L;

    private final TraceboardProperties properties;
    private final byte[] signingKey;
    private final Map<String, Long> revokedTokens = new ConcurrentHashMap<>();
    private final Map<String, Deque<Long>> failedAttemptsByIp = new ConcurrentHashMap<>();

    public TraceboardTokenService(TraceboardProperties properties) {
        this.properties = properties;
        String configuredSecret = properties.getAuth().getSecret();
        if (configuredSecret != null && !configuredSecret.isBlank()) {
            this.signingKey = configuredSecret.getBytes(StandardCharsets.UTF_8);
        } else {
            byte[] random = new byte[32];
            new SecureRandom().nextBytes(random);
            this.signingKey = random;
        }
    }

    public boolean isRateLimited(String clientIp) {
        String key = normalizeIp(clientIp);
        Deque<Long> deque = failedAttemptsByIp.get(key);
        if (deque == null) {
            return false;
        }
        pruneOldAttempts(deque, System.currentTimeMillis());
        return deque.size() >= MAX_FAILED_ATTEMPTS;
    }

    public void recordLoginFailure(String clientIp) {
        String key = normalizeIp(clientIp);
        long now = System.currentTimeMillis();
        Deque<Long> deque = failedAttemptsByIp.computeIfAbsent(key, k -> new ConcurrentLinkedDeque<>());
        pruneOldAttempts(deque, now);
        deque.addLast(now);
    }

    public void clearLoginFailures(String clientIp) {
        failedAttemptsByIp.remove(normalizeIp(clientIp));
    }

    public boolean verifyCredentials(String username, String password) {
        if (username == null || password == null) {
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
        if (token == null || token.isBlank()) {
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
        if (jti.isEmpty() || isRevoked(jti, nowSec)) {
            return null;
        }
        String username = claims.get("username") instanceof String s ? s : String.valueOf(claims.getOrDefault("sub", "ops"));
        return new VerifiedToken(username, jti, Instant.ofEpochSecond(expSec));
    }

    public void revoke(String token) {
        VerifiedToken verified = verifyToken(token);
        if (verified != null) {
            pruneRevoked(Instant.now().getEpochSecond());
            revokedTokens.put(verified.jti(), verified.expiresAt().getEpochSecond());
        }
    }

    private boolean isRevoked(String jti, long nowSec) {
        Long exp = revokedTokens.get(jti);
        if (exp == null) {
            return false;
        }
        if (exp <= nowSec) {
            revokedTokens.remove(jti);
            return false;
        }
        return true;
    }

    private void pruneRevoked(long nowSec) {
        revokedTokens.entrySet().removeIf(e -> e.getValue() <= nowSec);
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

    private static String normalizeIp(String ip) {
        return (ip == null || ip.isBlank()) ? "unknown" : ip.trim();
    }

    private static void pruneOldAttempts(Deque<Long> deque, long nowMs) {
        while (!deque.isEmpty()) {
            Long first = deque.peekFirst();
            if (first == null || nowMs - first > FAILURE_WINDOW_MS) {
                deque.pollFirst();
            } else {
                break;
            }
        }
    }

    public record IssuedToken(String token, Instant expiresAt) {
    }

    public record VerifiedToken(String username, String jti, Instant expiresAt) {
    }
}

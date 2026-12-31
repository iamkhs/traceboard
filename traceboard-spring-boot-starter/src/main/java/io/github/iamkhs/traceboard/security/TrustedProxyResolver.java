package io.github.iamkhs.traceboard.security;

import jakarta.servlet.http.HttpServletRequest;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;

/**
 * Resolves the real client IP address safely.
 * Forwarded headers ({@code X-Forwarded-For}, {@code X-Real-IP}) are trusted ONLY when
 * {@link HttpServletRequest#getRemoteAddr()} matches a configured trusted proxy IP or CIDR range.
 */
public final class TrustedProxyResolver {

    private final List<CidrMatcher> trustedMatchers;

    public TrustedProxyResolver(List<String> trustedProxies) {
        List<CidrMatcher> list = new ArrayList<>();
        if (trustedProxies != null) {
            for (String entry : trustedProxies) {
                if (entry != null && !entry.isBlank()) {
                    CidrMatcher matcher = CidrMatcher.parse(entry.trim());
                    if (matcher != null) {
                        list.add(matcher);
                    }
                }
            }
        }
        this.trustedMatchers = List.copyOf(list);
    }

    public String resolveClientIp(HttpServletRequest request) {
        if (request == null) {
            return "-";
        }
        String remoteAddr = normalizeLoopback(request.getRemoteAddr());
        if (remoteAddr != null && isTrustedProxy(remoteAddr)) {
            String forwarded = request.getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                String candidate = normalizeLoopback(forwarded.split(",")[0].trim());
                if (candidate != null) {
                    return candidate;
                }
            }
            String realIp = request.getHeader("X-Real-IP");
            if (realIp != null && !realIp.isBlank()) {
                String candidate = normalizeLoopback(realIp.trim());
                if (candidate != null) {
                    return candidate;
                }
            }
        }
        return remoteAddr != null ? remoteAddr : "-";
    }

    public boolean isTrustedProxy(String ip) {
        if (trustedMatchers.isEmpty() || ip == null || ip.isBlank()) {
            return false;
        }
        byte[] addrBytes = toAddressBytes(ip);
        if (addrBytes == null) {
            return false;
        }
        for (CidrMatcher matcher : trustedMatchers) {
            if (matcher.matches(addrBytes)) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeLoopback(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if ("0:0:0:0:0:0:0:1".equals(trimmed) || "::1".equals(trimmed)) {
            return "127.0.0.1";
        }
        return trimmed;
    }

    private static byte[] toAddressBytes(String ip) {
        try {
            return InetAddress.getByName(ip).getAddress();
        } catch (UnknownHostException ex) {
            return null;
        }
    }

    private record CidrMatcher(byte[] network, int prefixLength) {

        static CidrMatcher parse(String spec) {
            String normalized = spec;
            int slash = normalized.indexOf('/');
            String host = slash >= 0 ? normalized.substring(0, slash).trim() : normalized;
            if ("0:0:0:0:0:0:0:1".equals(host) || "::1".equals(host)) {
                host = "127.0.0.1";
            }
            byte[] bytes = toAddressBytes(host);
            if (bytes == null) {
                return null;
            }
            int maxBits = bytes.length * 8;
            int prefix = maxBits;
            if (slash >= 0) {
                try {
                    prefix = Integer.parseInt(normalized.substring(slash + 1).trim());
                } catch (NumberFormatException ex) {
                    return null;
                }
                if (prefix < 0 || prefix > maxBits) {
                    return null;
                }
            }
            return new CidrMatcher(bytes, prefix);
        }

        boolean matches(byte[] candidate) {
            if (candidate == null || candidate.length != network.length) {
                return false;
            }
            int fullBytes = prefixLength / 8;
            for (int i = 0; i < fullBytes; i++) {
                if (network[i] != candidate[i]) {
                    return false;
                }
            }
            int remainingBits = prefixLength % 8;
            if (remainingBits > 0) {
                int mask = (0xFF << (8 - remainingBits)) & 0xFF;
                return (network[fullBytes] & mask) == (candidate[fullBytes] & mask);
            }
            return true;
        }
    }
}

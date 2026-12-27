package io.github.iamkhs.traceboard.tracing;

import io.github.iamkhs.traceboard.TraceboardProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.security.Principal;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Correlates incoming HTTP requests with {@code X-Request-Id}, populates SLF4J MDC fields,
 * and attaches a compact latency trace ONLY when elapsed time exceeds {@code slowThresholdMs}.
 */
public class TraceboardRequestFilter extends OncePerRequestFilter {

    public static final String REQUEST_ID_HEADER = "X-Request-Id";
    public static final String MDC_REQUEST_ID = "requestId";
    public static final String MDC_CLIENT_IP = "clientIp";
    public static final String MDC_USER = "user";
    public static final String MDC_TENANT = "tenant";

    private static final Logger log = LoggerFactory.getLogger(TraceboardRequestFilter.class);
    private static final Pattern SAFE_CHARS = Pattern.compile("[^A-Za-z0-9._-]");

    private final TraceboardProperties properties;

    public TraceboardRequestFilter(TraceboardProperties properties) {
        this.properties = properties;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String requestId = resolveRequestId(request.getHeader(REQUEST_ID_HEADER));
        String previousRequestId = MDC.get(MDC_REQUEST_ID);
        String previousClientIp = MDC.get(MDC_CLIENT_IP);
        String previousTenant = MDC.get(MDC_TENANT);
        String previousUser = MDC.get(MDC_USER);

        MDC.put(MDC_REQUEST_ID, requestId);
        MDC.put(MDC_CLIENT_IP, resolveClientIp(request));
        String tenant = request.getHeader("X-Tenant-Id");
        if (tenant != null && !tenant.isBlank() && previousTenant == null) {
            MDC.put(MDC_TENANT, tenant.trim());
        }
        response.setHeader(REQUEST_ID_HEADER, requestId);

        String uri = request.getRequestURI();
        String basePath = properties.normalizedBasePath();
        boolean quiet = isQuietProbe(uri, request.getContextPath(), basePath);
        RequestTraceContext traceCtx = quiet ? null : RequestTraceContext.start();

        long startNanos = System.nanoTime();
        try {
            filterChain.doFilter(request, response);
        } finally {
            long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
            if (MDC.get(MDC_USER) == null) {
                Principal principal = request.getUserPrincipal();
                if (principal != null && principal.getName() != null
                        && !"anonymousUser".equals(principal.getName())) {
                    MDC.put(MDC_USER, principal.getName());
                }
            }

            if (traceCtx != null && elapsedMs >= properties.getSlowThresholdMs()) {
                MDC.put(RequestTraceContext.MDC_TRACE, traceCtx.toJson(elapsedMs));
            }

            String method = request.getMethod();
            int status = response.getStatus();

            if (quiet && status < 400) {
                log.debug("HTTP {} {} -> {} ({} ms)", method, uri, status, elapsedMs);
            } else if (status >= 500) {
                log.error("HTTP {} {} -> {} ({} ms)", method, uri, status, elapsedMs);
            } else if (status >= 400) {
                log.warn("HTTP {} {} -> {} ({} ms)", method, uri, status, elapsedMs);
            } else {
                log.info("HTTP {} {} -> {} ({} ms)", method, uri, status, elapsedMs);
            }

            RequestTraceContext.clear();
            MDC.remove(RequestTraceContext.MDC_TRACE);
            restoreMdc(MDC_REQUEST_ID, previousRequestId);
            restoreMdc(MDC_CLIENT_IP, previousClientIp);
            restoreMdc(MDC_TENANT, previousTenant);
            restoreMdc(MDC_USER, previousUser);
        }
    }

    private static void restoreMdc(String key, String previous) {
        if (previous == null) {
            MDC.remove(key);
        } else {
            MDC.put(key, previous);
        }
    }

    public static String resolveClientIp(HttpServletRequest request) {
        if (request == null) {
            return "-";
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        String raw = null;
        if (forwarded != null && !forwarded.isBlank()) {
            raw = forwarded.split(",")[0].trim();
        }
        if (raw == null || raw.isBlank()) {
            String realIp = request.getHeader("X-Real-IP");
            if (realIp != null && !realIp.isBlank()) {
                raw = realIp.trim();
            }
        }
        if (raw == null || raw.isBlank()) {
            raw = request.getRemoteAddr();
        }
        if (raw == null || raw.isBlank()) {
            return "-";
        }
        if ("0:0:0:0:0:0:0:1".equals(raw) || "::1".equals(raw)) {
            return "127.0.0.1";
        }
        return raw;
    }

    public static boolean isQuietProbe(String uri, String contextPath, String basePath) {
        if (uri == null || uri.isBlank()) {
            return false;
        }
        String rel = uri;
        if (contextPath != null && !contextPath.isEmpty() && rel.startsWith(contextPath)) {
            rel = rel.substring(contextPath.length());
        }
        if (rel.equals(basePath + "/api/auth/login")) {
            return false;
        }
        return rel.endsWith("/actuator/health")
                || rel.equals(basePath)
                || rel.startsWith(basePath + "/");
    }

    private String resolveRequestId(String incoming) {
        if (incoming != null && !incoming.isBlank()) {
            String sanitized = SAFE_CHARS.matcher(incoming.trim()).replaceAll("");
            if (!sanitized.isEmpty()) {
                return sanitized.length() > 64 ? sanitized.substring(0, 64) : sanitized;
            }
        }
        return "req-" + UUID.randomUUID().toString().substring(0, 8);
    }
}

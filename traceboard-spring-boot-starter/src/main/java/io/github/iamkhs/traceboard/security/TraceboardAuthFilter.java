package io.github.iamkhs.traceboard.security;

import io.github.iamkhs.traceboard.TraceboardProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Self-contained deny-by-default bearer-token guard protecting {@code ${traceboard.base-path}/**}.
 * <p>
 * Rejects path-normalization tricks ({@code ..}, {@code //}, {@code ;}, {@code \}, encoded traversal)
 * and permits ONLY the public UI shell, static {@code /assets/**}, and {@code /api/auth/login}
 * without a valid Traceboard token. Works identically with or without Spring Security.
 */
public class TraceboardAuthFilter extends OncePerRequestFilter {

    public static final String TOKEN_HEADER = "X-Traceboard-Token";
    public static final String ATTR_VERIFIED_TOKEN = "traceboard.verifiedToken";

    private final TraceboardProperties properties;
    private final TraceboardTokenService tokenService;

    public TraceboardAuthFilter(TraceboardProperties properties, TraceboardTokenService tokenService) {
        this.properties = properties;
        this.tokenService = tokenService;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String basePath = properties.normalizedBasePath();
        String uri = request.getRequestURI();
        if (uri == null) {
            filterChain.doFilter(request, response);
            return;
        }
        String contextPath = request.getContextPath();
        String rel = (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath))
                ? uri.substring(contextPath.length())
                : uri;

        String servletPath = request.getServletPath();
        boolean matchesTraceboard = rel.equals(basePath)
                || rel.startsWith(basePath + "/")
                || rel.startsWith(basePath + ";")
                || (servletPath != null && (servletPath.equals(basePath) || servletPath.startsWith(basePath + "/")));

        if (!matchesTraceboard) {
            filterChain.doFilter(request, response);
            return;
        }

        if (containsSuspiciousPathSequence(rel)) {
            writeError(response, HttpServletResponse.SC_BAD_REQUEST, "Invalid request path");
            return;
        }

        if (rel.startsWith(basePath + "/api/")) {
            response.setHeader("Cache-Control", "no-store");
            response.setHeader("Pragma", "no-cache");
            response.setHeader("X-Content-Type-Options", "nosniff");
        }

        if (isPublicTraceboardPath(rel, basePath, request.getMethod())) {
            filterChain.doFilter(request, response);
            return;
        }

        String token = extractToken(request);
        TraceboardTokenService.VerifiedToken verified = tokenService.verifyToken(token);
        if (verified == null) {
            writeError(response, HttpServletResponse.SC_UNAUTHORIZED,
                    "Unauthorized: valid Traceboard bearer token required");
            return;
        }

        request.setAttribute(ATTR_VERIFIED_TOKEN, verified);
        filterChain.doFilter(request, response);
    }

    static boolean containsSuspiciousPathSequence(String path) {
        if (path == null) {
            return true;
        }
        String lower = path.toLowerCase(Locale.ENGLISH);
        return path.contains("..")
                || path.contains("//")
                || path.contains(";")
                || path.contains("\\")
                || lower.contains("%2e")
                || lower.contains("%2f")
                || lower.contains("%5c");
    }

    static boolean isPublicTraceboardPath(String rel, String basePath, String method) {
        if ("OPTIONS".equalsIgnoreCase(method)) {
            return true;
        }
        if (rel.equals(basePath) || rel.equals(basePath + "/")) {
            return true;
        }
        if (rel.equals(basePath + "/api/auth/login")) {
            return true;
        }
        return rel.startsWith(basePath + "/assets/");
    }

    /**
     * Extracts Traceboard's token from {@code X-Traceboard-Token} first so host apps with global
     * {@code Authorization: Bearer} JWT filters never clash with Traceboard, falling back to
     * {@code Authorization: Bearer} for backwards compatibility.
     */
    public static String extractToken(HttpServletRequest request) {
        if (request == null) {
            return "";
        }
        String custom = request.getHeader(TOKEN_HEADER);
        if (custom != null && !custom.isBlank()) {
            return custom.trim();
        }
        String auth = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (auth != null && auth.startsWith("Bearer ")) {
            return auth.substring(7).trim();
        }
        return "";
    }

    private static void writeError(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.getWriter().write("{\"status\":" + status + ",\"error\":\"" + message + "\"}");
    }
}

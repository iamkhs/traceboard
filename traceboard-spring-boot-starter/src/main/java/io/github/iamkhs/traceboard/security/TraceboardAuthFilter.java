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

/**
 * Self-contained bearer-token guard protecting {@code ${traceboard.base-path}/api/**}
 * (excluding {@code /api/auth/login}). Works identically with or without Spring Security.
 */
public class TraceboardAuthFilter extends OncePerRequestFilter {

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
        String contextPath = request.getContextPath();
        String rel = (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath))
                ? uri.substring(contextPath.length())
                : uri;

        String apiPrefix = basePath + "/api/";
        String loginPath = basePath + "/api/auth/login";
        if (!rel.startsWith(apiPrefix) || rel.equals(loginPath) || "OPTIONS".equalsIgnoreCase(request.getMethod())) {
            filterChain.doFilter(request, response);
            return;
        }

        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        String token = (header != null && header.startsWith("Bearer ")) ? header.substring(7).trim() : "";
        TraceboardTokenService.VerifiedToken verified = tokenService.verifyToken(token);
        if (verified == null) {
            writeUnauthorized(response, "Unauthorized: valid Traceboard bearer token required");
            return;
        }

        request.setAttribute(ATTR_VERIFIED_TOKEN, verified);
        filterChain.doFilter(request, response);
    }

    private static void writeUnauthorized(HttpServletResponse response, String message) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"status\":401,\"error\":\"" + message + "\"}");
    }
}

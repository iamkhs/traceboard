package io.github.iamkhs.traceboard.web;

import io.github.iamkhs.traceboard.TraceboardProperties;
import io.github.iamkhs.traceboard.security.TraceboardAuthFilter;
import io.github.iamkhs.traceboard.security.TraceboardTokenService;
import io.github.iamkhs.traceboard.security.TrustedProxyResolver;
import io.github.iamkhs.traceboard.service.TraceboardArchiveService;
import io.github.iamkhs.traceboard.service.TraceboardLogQueryService;
import io.github.iamkhs.traceboard.service.TraceboardSummaryService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StreamUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Thin Traceboard REST API, UI, and static asset controller.
 * Uses zero Jackson imports so a single starter JAR works on Spring Boot 3.4+ and 4.x.
 */
@RestController
@RequestMapping("${traceboard.base-path:/traceboard}")
public class TraceboardController {

    private static final Map<String, AssetSpec> ALLOWED_ASSETS = Map.of(
            "css/traceboard.css", new AssetSpec("static/traceboard/css/traceboard.css", "text/css;charset=UTF-8"),
            "js/api.js", new AssetSpec("static/traceboard/js/api.js", "application/javascript;charset=UTF-8"),
            "js/format.js", new AssetSpec("static/traceboard/js/format.js", "application/javascript;charset=UTF-8"),
            "js/summary.js", new AssetSpec("static/traceboard/js/summary.js", "application/javascript;charset=UTF-8"),
            "js/logs.js", new AssetSpec("static/traceboard/js/logs.js", "application/javascript;charset=UTF-8"),
            "js/archives.js", new AssetSpec("static/traceboard/js/archives.js", "application/javascript;charset=UTF-8"),
            "js/app.js", new AssetSpec("static/traceboard/js/app.js", "application/javascript;charset=UTF-8")
    );

    private final TraceboardProperties properties;
    private final TraceboardTokenService tokenService;
    private final TrustedProxyResolver proxyResolver;
    private final TraceboardSummaryService summaryService;
    private final TraceboardLogQueryService logQueryService;
    private final TraceboardArchiveService archiveService;
    private final Resource indexHtml = new ClassPathResource("static/traceboard/index.html");

    public TraceboardController(
            TraceboardProperties properties,
            TraceboardTokenService tokenService,
            TrustedProxyResolver proxyResolver,
            TraceboardSummaryService summaryService,
            TraceboardLogQueryService logQueryService,
            TraceboardArchiveService archiveService
    ) {
        this.properties = properties;
        this.tokenService = tokenService;
        this.proxyResolver = proxyResolver;
        this.summaryService = summaryService;
        this.logQueryService = logQueryService;
        this.archiveService = archiveService;
    }

    @GetMapping(value = {"", "/"}, produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> ui(HttpServletRequest request) throws IOException {
        String contextPath = request != null && request.getContextPath() != null ? request.getContextPath() : "";
        String mountBase = contextPath + properties.normalizedBasePath();
        try (InputStream is = indexHtml.getInputStream()) {
            String html = StreamUtils.copyToString(is, StandardCharsets.UTF_8)
                    .replace("{{BASE_PATH}}", mountBase);
            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType("text/html;charset=UTF-8"))
                    .body(html);
        }
    }

    @GetMapping("/assets/{folder}/{file}")
    public ResponseEntity<String> asset(
            @PathVariable String folder,
            @PathVariable String file
    ) throws IOException {
        AssetSpec spec = ALLOWED_ASSETS.get(folder + "/" + file);
        if (spec == null) {
            return ResponseEntity.notFound().build();
        }
        Resource resource = new ClassPathResource(spec.classpathLocation());
        if (!resource.exists()) {
            return ResponseEntity.notFound().build();
        }
        try (InputStream is = resource.getInputStream()) {
            String content = StreamUtils.copyToString(is, StandardCharsets.UTF_8);
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePublic())
                    .contentType(MediaType.parseMediaType(spec.contentType()))
                    .body(content);
        }
    }

    @PostMapping("/api/auth/login")
    public ResponseEntity<Map<String, Object>> login(
            @RequestBody(required = false) Map<String, String> body,
            HttpServletRequest request
    ) {
        String clientIp = proxyResolver.resolveClientIp(request);
        if (tokenService.isRateLimited(clientIp)) {
            throw new TraceboardApiException(HttpStatus.TOO_MANY_REQUESTS,
                    "Too many failed login attempts. Try again in a few minutes.");
        }
        String username = body != null ? body.get("username") : null;
        String password = body != null ? body.get("password") : null;
        if (!tokenService.verifyCredentials(username, password)) {
            tokenService.recordLoginFailure(clientIp);
            throw new TraceboardApiException(HttpStatus.UNAUTHORIZED, "Invalid Traceboard credentials");
        }
        tokenService.clearLoginFailures(clientIp);
        String resolvedUser = username.trim();
        TraceboardTokenService.IssuedToken issued = tokenService.issueToken(resolvedUser);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("token", issued.token());
        data.put("username", resolvedUser);
        data.put("role", "TRACEBOARD");
        data.put("expiresAt", issued.expiresAt().toString());
        return ok(data, "Authenticated");
    }

    @PostMapping("/api/auth/logout")
    public ResponseEntity<Map<String, Object>> logout(HttpServletRequest request) {
        String token = TraceboardAuthFilter.extractToken(request);
        if (!token.isEmpty()) {
            tokenService.revoke(token);
        }
        return ok(Map.of("loggedOut", true), "Signed out");
    }

    @GetMapping("/api/summary")
    public ResponseEntity<Map<String, Object>> getSummary() {
        return ok(summaryService.getSummary(), "Fetched Traceboard summary");
    }

    @GetMapping("/api/entries")
    public ResponseEntity<Map<String, Object>> getEntries(
            @RequestParam(required = false, defaultValue = "ALL") String level,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String requestId,
            @RequestParam(required = false) String user,
            @RequestParam(required = false) String clientIp,
            @RequestParam(required = false) String tenant,
            @RequestParam(required = false) String logger,
            @RequestParam(required = false) String httpMethod,
            @RequestParam(required = false) String statusGroup,
            @RequestParam(required = false) Long minDurationMs,
            @RequestParam(required = false) Boolean hasException,
            @RequestParam(required = false, defaultValue = "true") Boolean excludeMonitor,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false, defaultValue = "200") Integer lines
    ) {
        TraceboardLogQueryService.LogQuery query = new TraceboardLogQueryService.LogQuery(
                level, search, requestId, user, clientIp, tenant, logger,
                httpMethod, statusGroup, minDurationMs, hasException, excludeMonitor,
                from, to, lines
        );
        return ok(logQueryService.queryEntries(query), "Fetched structured log entries");
    }

    @GetMapping("/api/archives")
    public ResponseEntity<Map<String, Object>> listArchives() {
        return ok(archiveService.listArchives(), "Fetched archived logs");
    }

    @GetMapping("/api/archives/{fileName}/preview")
    public ResponseEntity<Map<String, Object>> previewArchive(
            @PathVariable String fileName,
            @RequestParam(required = false, defaultValue = "ALL") String level,
            @RequestParam(required = false) String search,
            @RequestParam(required = false, defaultValue = "200") Integer lines
    ) {
        return ok(archiveService.previewArchive(fileName, level, search, lines), "Fetched archived log preview");
    }

    @GetMapping("/api/archives/{fileName:.+}")
    public ResponseEntity<byte[]> downloadArchive(@PathVariable String fileName) {
        byte[] content = archiveService.readArchiveBytes(fileName);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/gzip"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + fileName + "\"")
                .body(content);
    }

    @GetMapping("/api/logs/download")
    public ResponseEntity<byte[]> downloadLog(@RequestParam(defaultValue = "app") String type) {
        TraceboardArchiveService.DownloadableLog file = archiveService.readActiveLog(type);
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_PLAIN)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + file.fileName() + "\"")
                .body(file.content());
    }

    private ResponseEntity<Map<String, Object>> ok(Object data, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", 200);
        body.put("message", message);
        body.put("data", data);
        return ResponseEntity.ok(body);
    }

    private record AssetSpec(String classpathLocation, String contentType) {
    }
}

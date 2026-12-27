package io.github.iamkhs.traceboard.web;

import io.github.iamkhs.traceboard.TraceboardProperties;
import io.github.iamkhs.traceboard.json.SimpleJson;
import io.github.iamkhs.traceboard.security.TraceboardAuthFilter;
import io.github.iamkhs.traceboard.security.TraceboardTokenService;
import io.github.iamkhs.traceboard.tracing.TraceboardRequestFilter;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.util.StreamUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.sql.DataSource;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryUsage;
import java.lang.management.ThreadMXBean;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

/**
 * Self-contained Traceboard REST API and UI controller.
 * Uses zero Jackson imports so a single starter JAR works on Spring Boot 3.4+ and 4.x.
 */
@RestController
@RequestMapping("${traceboard.base-path:/traceboard}")
public class TraceboardController {

    private static final int MIN_LINES = 1;
    private static final int MAX_LINES = 1000;
    private static final int MAX_PREVIEW_LINES = 500;
    private static final int MAX_ARCHIVE_SCAN_LINES = 50_000;
    private static final int MAX_RANGE_SCAN_LINES = 200_000;
    private static final long MAX_RANGE_SCAN_MS = 3_000L;
    private static final int SUMMARY_SAMPLE_LIMIT = MAX_LINES * 3;
    private static final int TAIL_MAX_BYTES = 4 * 1024 * 1024;
    private static final int TAIL_CHUNK_SIZE = 65_536;

    private static final Pattern ARCHIVE_NAME_PATTERN = Pattern.compile("^[A-Za-z0-9._-]+\\.gz$");
    private static final Pattern DATED_ARCHIVE_PATTERN = Pattern.compile("^(app-json|app)-(\\d{4}-\\d{2}-\\d{2})\\.(\\d+)\\.log\\.gz$");
    private static final Pattern PLAIN_LOG_PATTERN = Pattern.compile(
            "^(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3})\\s+(\\w+)\\s+\\[([^\\]]*)\\]\\s+\\[([^\\]]*)\\]\\s+\\[([^:\\]]*):([^\\]]*)\\]\\s+(\\S+)\\s+-\\s+(.*)$");
    private static final Pattern PLAIN_LOG_LEGACY_PATTERN = Pattern.compile(
            "^(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3})\\s+(\\w+)\\s+\\[([^\\]]*)\\]\\s+\\[([^:\\]]*):([^\\]]*)\\]\\s+(\\S+)\\s+-\\s+(.*)$");
    private static final Pattern HTTP_ACCESS_PATTERN = Pattern.compile(
            "^HTTP\\s+(GET|POST|PUT|PATCH|DELETE|OPTIONS|HEAD)\\s+(\\S+)\\s+->\\s+(\\d{3})\\s+\\((\\d+)\\s+ms\\)$");
    private static final DateTimeFormatter PLAIN_TS_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

    private final TraceboardProperties properties;
    private final TraceboardTokenService tokenService;
    private final Environment environment;
    private final ObjectProvider<DataSource> dataSourceProvider;
    private final Resource indexHtml = new ClassPathResource("static/traceboard/index.html");

    public TraceboardController(
            TraceboardProperties properties,
            TraceboardTokenService tokenService,
            Environment environment,
            ObjectProvider<DataSource> dataSourceProvider
    ) {
        this.properties = properties;
        this.tokenService = tokenService;
        this.environment = environment;
        this.dataSourceProvider = dataSourceProvider;
    }

    @GetMapping(value = {"", "/"}, produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> ui() throws IOException {
        try (InputStream is = indexHtml.getInputStream()) {
            String html = StreamUtils.copyToString(is, StandardCharsets.UTF_8);
            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType("text/html;charset=UTF-8"))
                    .body(html);
        }
    }

    @PostMapping("/api/auth/login")
    public ResponseEntity<Map<String, Object>> login(
            @RequestBody(required = false) Map<String, String> body,
            HttpServletRequest request
    ) {
        String clientIp = TraceboardRequestFilter.resolveClientIp(request);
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
        MemoryMXBean memoryMXBean = ManagementFactory.getMemoryMXBean();
        MemoryUsage heap = memoryMXBean.getHeapMemoryUsage();
        long heapUsed = heap.getUsed();
        long heapMax = heap.getMax() > 0 ? heap.getMax() : heap.getCommitted();
        double heapPercent = heapMax > 0 ? roundOneDecimal((heapUsed * 100.0) / heapMax) : 0.0;

        MemoryUsage nonHeap = memoryMXBean.getNonHeapMemoryUsage();
        long nonHeapUsed = Math.max(0L, nonHeap.getUsed());

        ThreadMXBean threadMXBean = ManagementFactory.getThreadMXBean();
        Map<String, Object> threads = new LinkedHashMap<>();
        threads.put("live", threadMXBean.getThreadCount());
        threads.put("peak", threadMXBean.getPeakThreadCount());
        threads.put("daemon", threadMXBean.getDaemonThreadCount());

        Map<String, Object> dbPool = readDbPoolStats(dataSourceProvider.getIfAvailable());

        Path base = baseLogDir();
        List<Map<String, Object>> logFiles = List.of(
                describeFile(base.resolve("app.log")),
                describeFile(base.resolve("error.log")),
                describeFile(base.resolve("app-json.log"))
        );

        Map<String, Object> disk = describeDiskUsage(base);
        int archiveCount = listArchivePaths().size();

        long slowThresholdMs = properties.getSlowThresholdMs();
        LoadedEntries loaded = loadEntries(SUMMARY_SAMPLE_LIMIT);
        int info = 0, warn = 0, error = 0;
        int requests2xx = 0, requests3xx = 0, requests4xx = 0, requests5xx = 0, httpTotal = 0;
        long totalDurationMs = 0L, maxDurationMs = 0L;
        int slowCount = 0;
        int totalAppEntries = 0;

        for (Map<String, Object> entry : loaded.entries()) {
            if (isQuietSelfEntry(entry)) {
                continue;
            }
            totalAppEntries++;
            String lvl = String.valueOf(entry.getOrDefault("level", "INFO")).toUpperCase(Locale.ENGLISH);
            switch (lvl) {
                case "ERROR" -> error++;
                case "WARN" -> warn++;
                default -> info++;
            }
            if (entry.get("httpStatus") instanceof Integer status) {
                httpTotal++;
                switch (status / 100) {
                    case 2 -> requests2xx++;
                    case 3 -> requests3xx++;
                    case 4 -> requests4xx++;
                    case 5 -> requests5xx++;
                    default -> {
                    }
                }
            }
            if (entry.get("durationMs") instanceof Long dur) {
                totalDurationMs += dur;
                if (dur > maxDurationMs) maxDurationMs = dur;
                if (dur >= slowThresholdMs) slowCount++;
            }
        }

        Map<String, Object> recentCounts = new LinkedHashMap<>();
        recentCounts.put("info", info);
        recentCounts.put("warn", warn);
        recentCounts.put("error", error);
        recentCounts.put("total", totalAppEntries);

        Map<String, Object> httpStats = new LinkedHashMap<>();
        httpStats.put("total", httpTotal);
        httpStats.put("requests2xx", requests2xx);
        httpStats.put("requests3xx", requests3xx);
        httpStats.put("requests4xx", requests4xx);
        httpStats.put("requests5xx", requests5xx);
        httpStats.put("avgDurationMs", httpTotal > 0 ? Math.round((double) totalDurationMs / httpTotal) : 0L);
        httpStats.put("maxDurationMs", maxDurationMs);
        httpStats.put("slowCount", slowCount);
        httpStats.put("slowThresholdMs", slowThresholdMs);

        Map<String, Object> retentionPolicy = new LinkedHashMap<>();
        retentionPolicy.put("maxFileSize", "50MB");
        retentionPolicy.put("maxHistoryDays", 30);
        retentionPolicy.put("totalSizeCap", "2GB");
        retentionPolicy.put("archiveFormat", "gzip (.gz)");

        String[] profiles = environment.getActiveProfiles().length > 0
                ? environment.getActiveProfiles()
                : environment.getDefaultProfiles();

        String appName = properties.getAppName();
        if (appName == null || appName.isBlank()) {
            appName = environment.getProperty("spring.application.name", "Spring Boot App");
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("appName", appName);
        payload.put("status", "UP");
        payload.put("uptimeSeconds", ManagementFactory.getRuntimeMXBean().getUptime() / 1000L);
        payload.put("javaVersion", System.getProperty("java.version"));
        payload.put("cpuCores", Runtime.getRuntime().availableProcessors());
        payload.put("activeProfiles", List.of(profiles));
        payload.put("heapUsedBytes", heapUsed);
        payload.put("heapMaxBytes", heapMax);
        payload.put("heapUsedPercent", heapPercent);
        payload.put("nonHeapUsedBytes", nonHeapUsed);
        payload.put("threads", threads);
        payload.put("dbPool", dbPool);
        payload.put("disk", disk);
        payload.put("retentionPolicy", retentionPolicy);
        payload.put("logFiles", logFiles);
        payload.put("archiveCount", archiveCount);
        payload.put("logSource", loaded.source());
        payload.put("recentCounts", recentCounts);
        payload.put("httpStats", httpStats);
        return ok(payload, "Fetched Traceboard summary");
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
        int limit = clampLines(lines, MAX_LINES);
        boolean hideMonitor = excludeMonitor == null || excludeMonitor;

        Set<String> levelFilters = normalizeLevels(level);
        String searchFilter = normalizeLower(search);
        String reqFilter = normalizeLower(requestId);
        String userFilter = normalizeLower(user);
        String ipFilter = normalizeLower(clientIp);
        String tenantFilter = normalizeLower(tenant);
        String loggerFilter = normalizeLower(logger);
        String methodFilter = normalizeUpper(httpMethod);
        String statusGroupFilter = normalizeLower(statusGroup);
        Instant fromInstant = parseOptionalInstant(from);
        Instant toInstant = parseOptionalInstant(to);

        if (fromInstant != null && toInstant != null && fromInstant.isAfter(toInstant)) {
            throw new TraceboardApiException(HttpStatus.BAD_REQUEST,
                    "Invalid time range: 'from' must be before or equal to 'to'");
        }

        Map<String, Integer> levelCounts = new LinkedHashMap<>();
        levelCounts.put("INFO", 0);
        levelCounts.put("WARN", 0);
        levelCounts.put("ERROR", 0);

        Map<String, Integer> statusCounts = new LinkedHashMap<>();
        statusCounts.put("2xx", 0);
        statusCounts.put("3xx", 0);
        statusCounts.put("4xx", 0);
        statusCounts.put("5xx", 0);

        Set<String> tenantSet = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        Set<String> loggerSet = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        Set<String> methodSet = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        int[] counters = new int[2]; // [0] = exceptionCount, [1] = slowCount

        boolean isRangeMode = fromInstant != null || toInstant != null;
        LoadedEntries tailCandidate = null;
        if (!isRangeMode) {
            tailCandidate = loadEntries(MAX_LINES * 3);
        } else if (toInstant == null && fromInstant != null) {
            LoadedEntries probe = loadEntries(MAX_LINES * 3);
            if (!probe.entries().isEmpty()) {
                Instant oldestTs = parseTimestampInstant(String.valueOf(probe.entries().get(0).getOrDefault("timestamp", "")));
                if (oldestTs != null && !oldestTs.isAfter(fromInstant)) {
                    tailCandidate = probe;
                    isRangeMode = false;
                }
            }
        }

        String mode = isRangeMode ? "range" : "recent";
        String sourceLabel;
        List<String> sourcesSearched;
        int scannedLines;
        boolean truncated = false;
        int totalMatched = 0;
        List<Map<String, Object>> tail;

        if (!isRangeMode) {
            LoadedEntries loaded = tailCandidate != null ? tailCandidate : loadEntries(MAX_LINES * 3);
            sourceLabel = loaded.source();
            sourcesSearched = List.of(loaded.source());
            scannedLines = loaded.entries().size();

            List<Map<String, Object>> matched = new ArrayList<>();
            for (Map<String, Object> entry : loaded.entries()) {
                if (hideMonitor && isQuietSelfEntry(entry)) {
                    continue;
                }
                accumulateFacets(entry, levelCounts, statusCounts, tenantSet, loggerSet, methodSet, counters);
                if (matchesFilters(entry, levelFilters, reqFilter, userFilter, ipFilter, tenantFilter,
                        loggerFilter, methodFilter, statusGroupFilter, minDurationMs, hasException,
                        fromInstant, toInstant, searchFilter)) {
                    matched.add(entry);
                }
            }
            totalMatched = matched.size();
            int fromIndex = Math.max(0, matched.size() - limit);
            tail = new ArrayList<>(matched.subList(fromIndex, matched.size()));
            Collections.reverse(tail);
        } else {
            List<Path> candidateSources = resolveRangeSources(fromInstant, toInstant);
            sourcesSearched = new ArrayList<>(candidateSources.size());
            Deque<Map<String, Object>> ring = new ArrayDeque<>(limit);
            long deadlineNanos = System.nanoTime() + MAX_RANGE_SCAN_MS * 1_000_000L;
            scannedLines = 0;

            outer:
            for (Path sourceFile : candidateSources) {
                sourcesSearched.add(sourceFile.getFileName().toString());
                boolean isGzip = sourceFile.getFileName().toString().endsWith(".gz");
                try (BufferedReader reader = openLogReader(sourceFile, isGzip)) {
                    String line;
                    Map<String, Object> lastPlainEntry = null;
                    while ((line = reader.readLine()) != null) {
                        scannedLines++;
                        if (scannedLines > MAX_RANGE_SCAN_LINES) {
                            truncated = true;
                            break outer;
                        }
                        if ((scannedLines & 1023) == 0 && System.nanoTime() > deadlineNanos) {
                            truncated = true;
                            break outer;
                        }
                        if (line.isBlank()) {
                            continue;
                        }

                        String fastTsRaw = extractTimestampFast(line);
                        if (fastTsRaw != null) {
                            Instant fastTs = parseTimestampInstant(fastTsRaw);
                            if (fastTs != null) {
                                if (fromInstant != null && fastTs.isBefore(fromInstant)) {
                                    lastPlainEntry = null;
                                    continue;
                                }
                                if (toInstant != null && fastTs.isAfter(toInstant)) {
                                    break;
                                }
                            }
                        } else if (lastPlainEntry != null && !line.trim().startsWith("{")) {
                            String existing = lastPlainEntry.get("exception") instanceof String s ? s + "\n" : "";
                            lastPlainEntry.put("exception", existing + line);
                            lastPlainEntry.put("hasException", true);
                            continue;
                        } else if (!line.trim().startsWith("{")) {
                            continue;
                        }

                        Map<String, Object> entry = parseArchiveLine(line);
                        if (entry == null) {
                            if (lastPlainEntry != null) {
                                String existing = lastPlainEntry.get("exception") instanceof String s ? s + "\n" : "";
                                lastPlainEntry.put("exception", existing + line);
                                lastPlainEntry.put("hasException", true);
                            }
                            continue;
                        }
                        lastPlainEntry = entry;

                        Instant entryTs = parseTimestampInstant(String.valueOf(entry.getOrDefault("timestamp", "")));
                        if (entryTs == null) {
                            continue;
                        }
                        if (fromInstant != null && entryTs.isBefore(fromInstant)) {
                            continue;
                        }
                        if (toInstant != null && entryTs.isAfter(toInstant)) {
                            break;
                        }

                        if (hideMonitor && isQuietSelfEntry(entry)) {
                            continue;
                        }
                        accumulateFacets(entry, levelCounts, statusCounts, tenantSet, loggerSet, methodSet, counters);
                        if (matchesFilters(entry, levelFilters, reqFilter, userFilter, ipFilter, tenantFilter,
                                loggerFilter, methodFilter, statusGroupFilter, minDurationMs, hasException,
                                null, null, searchFilter)) {
                            totalMatched++;
                            if (ring.size() >= limit) {
                                ring.pollFirst();
                            }
                            ring.addLast(entry);
                        }
                    }
                } catch (IOException ignored) {
                }
            }

            if (scannedLines > MAX_RANGE_SCAN_LINES) {
                scannedLines = MAX_RANGE_SCAN_LINES;
            }
            tail = new ArrayList<>(ring);
            Collections.reverse(tail);
            sourceLabel = sourcesSearched.isEmpty()
                    ? "none"
                    : (sourcesSearched.size() == 1 ? sourcesSearched.get(0) : sourcesSearched.size() + " files");
        }

        Map<String, Object> facets = new LinkedHashMap<>();
        facets.put("tenants", new ArrayList<>(tenantSet));
        facets.put("loggers", new ArrayList<>(loggerSet));
        facets.put("httpMethods", new ArrayList<>(methodSet));
        facets.put("statusCounts", statusCounts);
        facets.put("exceptionCount", counters[0]);
        facets.put("slowCount", counters[1]);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("mode", mode);
        payload.put("source", sourceLabel);
        payload.put("sourcesSearched", sourcesSearched);
        payload.put("scannedLines", scannedLines);
        payload.put("truncated", truncated);
        payload.put("totalMatched", totalMatched);
        payload.put("returned", tail.size());
        payload.put("levelCounts", levelCounts);
        payload.put("facets", facets);
        payload.put("entries", tail);
        return ok(payload, "Fetched structured log entries");
    }

    @GetMapping("/api/archives")
    public ResponseEntity<Map<String, Object>> listArchives() {
        List<Map<String, Object>> archives = listArchivePaths().stream()
                .map(this::describeFile)
                .toList();
        return ok(archives, "Fetched archived logs");
    }

    @GetMapping("/api/archives/{fileName}/preview")
    public ResponseEntity<Map<String, Object>> previewArchive(
            @PathVariable String fileName,
            @RequestParam(required = false, defaultValue = "ALL") String level,
            @RequestParam(required = false) String search,
            @RequestParam(required = false, defaultValue = "200") Integer lines
    ) {
        Path target = resolveValidatedArchive(fileName);
        int limit = clampLines(lines, MAX_PREVIEW_LINES);
        Set<String> levelFilters = normalizeLevels(level);
        String searchFilter = normalizeLower(search);

        Deque<Map<String, Object>> ring = new ArrayDeque<>(limit);
        int totalMatched = 0;
        int scanned = 0;
        boolean truncated = false;
        Map<String, Object> lastPlainEntry = null;

        try (BufferedReader reader = openLogReader(target, true)) {
            String line;
            while ((line = reader.readLine()) != null) {
                scanned++;
                if (scanned > MAX_ARCHIVE_SCAN_LINES) {
                    truncated = true;
                    break;
                }
                if (line.isBlank()) {
                    continue;
                }
                Map<String, Object> entry = parseArchiveLine(line);
                if (entry == null && lastPlainEntry != null) {
                    String existing = lastPlainEntry.get("exception") instanceof String s ? s + "\n" : "";
                    lastPlainEntry.put("exception", existing + line);
                    lastPlainEntry.put("hasException", true);
                    continue;
                }
                if (entry == null) {
                    entry = fallbackRawEntry(line);
                }
                lastPlainEntry = entry;
                if (!levelFilters.isEmpty()) {
                    String entryLvl = String.valueOf(entry.getOrDefault("level", "INFO")).toUpperCase(Locale.ENGLISH);
                    if (!levelFilters.contains(entryLvl)) {
                        continue;
                    }
                }
                if (searchFilter != null && !matchesSearch(entry, searchFilter)) {
                    continue;
                }
                totalMatched++;
                if (ring.size() >= limit) {
                    ring.pollFirst();
                }
                ring.addLast(entry);
            }
        } catch (IOException ex) {
            throw new TraceboardApiException(HttpStatus.BAD_REQUEST, "Unable to read gzip archive: " + fileName);
        }

        List<Map<String, Object>> entries = new ArrayList<>(ring);
        Collections.reverse(entries);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("fileName", fileName);
        payload.put("scannedLines", Math.min(scanned, MAX_ARCHIVE_SCAN_LINES));
        payload.put("truncated", truncated);
        payload.put("totalMatched", totalMatched);
        payload.put("returned", entries.size());
        payload.put("entries", entries);
        return ok(payload, "Fetched archived log preview");
    }

    @GetMapping("/api/archives/{fileName:.+}")
    public ResponseEntity<byte[]> downloadArchive(@PathVariable String fileName) {
        Path target = resolveValidatedArchive(fileName);
        try {
            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType("application/gzip"))
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + fileName + "\"")
                    .body(Files.readAllBytes(target));
        } catch (IOException ex) {
            throw new TraceboardApiException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to read archive: " + fileName);
        }
    }

    @GetMapping("/api/logs/download")
    public ResponseEntity<byte[]> downloadLog(@RequestParam(defaultValue = "app") String type) {
        String fileName = switch (type.trim().toLowerCase(Locale.ENGLISH)) {
            case "app" -> "app.log";
            case "error" -> "error.log";
            case "json" -> "app-json.log";
            default -> throw new TraceboardApiException(HttpStatus.BAD_REQUEST,
                    "Invalid log type. Supported values: app, error, json");
        };
        Path file = baseLogDir().resolve(fileName);
        if (!Files.exists(file) || !Files.isRegularFile(file)) {
            throw new TraceboardApiException(HttpStatus.NOT_FOUND, "Log file not found: " + fileName);
        }
        try {
            return ResponseEntity.ok()
                    .contentType(MediaType.TEXT_PLAIN)
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + fileName + "\"")
                    .body(Files.readAllBytes(file));
        } catch (IOException ex) {
            throw new TraceboardApiException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to read log file: " + fileName);
        }
    }

    private ResponseEntity<Map<String, Object>> ok(Object data, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", 200);
        body.put("message", message);
        body.put("data", data);
        return ResponseEntity.ok(body);
    }

    private Map<String, Object> readDbPoolStats(DataSource ds) {
        Map<String, Object> dbPool = new LinkedHashMap<>();
        dbPool.put("active", 0);
        dbPool.put("idle", 0);
        dbPool.put("total", 0);
        dbPool.put("max", 0);
        dbPool.put("pending", 0);
        if (ds == null) {
            return dbPool;
        }
        Object current = ds;
        int depth = 0;
        while (current != null && depth < 5) {
            if ("com.zaxxer.hikari.HikariDataSource".equals(current.getClass().getName())) {
                try {
                    Method getPool = current.getClass().getMethod("getHikariPoolMXBean");
                    Method getMax = current.getClass().getMethod("getMaximumPoolSize");
                    Object bean = getPool.invoke(current);
                    if (bean != null) {
                        dbPool.put("active", invokeInt(bean, "getActiveConnections"));
                        dbPool.put("idle", invokeInt(bean, "getIdleConnections"));
                        dbPool.put("total", invokeInt(bean, "getTotalConnections"));
                        dbPool.put("pending", invokeInt(bean, "getThreadsAwaitingConnection"));
                        dbPool.put("max", getMax.invoke(current));
                    }
                } catch (ReflectiveOperationException ignored) {
                }
                return dbPool;
            }
            if (current instanceof DelegatingDataSource delegating) {
                current = delegating.getTargetDataSource();
                depth++;
                continue;
            }
            break;
        }
        return dbPool;
    }

    private static int invokeInt(Object target, String methodName) throws ReflectiveOperationException {
        Object val = target.getClass().getMethod(methodName).invoke(target);
        return val instanceof Number n ? n.intValue() : 0;
    }

    private Path resolveValidatedArchive(String fileName) {
        if (fileName == null || !ARCHIVE_NAME_PATTERN.matcher(fileName).matches() || fileName.contains("..")) {
            throw new TraceboardApiException(HttpStatus.BAD_REQUEST, "Invalid archive filename");
        }
        Path archiveDir = baseLogDir().resolve("archive").normalize();
        Path target = archiveDir.resolve(fileName).normalize();
        if (!target.startsWith(archiveDir)) {
            throw new TraceboardApiException(HttpStatus.BAD_REQUEST, "Invalid archive path");
        }
        if (!Files.exists(target) || !Files.isRegularFile(target)) {
            throw new TraceboardApiException(HttpStatus.NOT_FOUND, "Archive file not found: " + fileName);
        }
        return target;
    }

    private Path baseLogDir() {
        return Path.of(properties.getLogDir()).toAbsolutePath().normalize();
    }

    private Map<String, Object> describeDiskUsage(Path dir) {
        Map<String, Object> disk = new LinkedHashMap<>();
        try {
            Path probe = Files.exists(dir) ? dir : dir.getParent();
            if (probe == null || !Files.exists(probe)) {
                probe = Path.of(".").toAbsolutePath().normalize();
            }
            FileStore store = Files.getFileStore(probe);
            long total = store.getTotalSpace();
            long free = store.getUsableSpace();
            long used = Math.max(0L, total - free);
            double usedPercent = total > 0 ? roundOneDecimal((used * 100.0) / total) : 0.0;
            disk.put("totalBytes", total);
            disk.put("freeBytes", free);
            disk.put("usedPercent", usedPercent);
        } catch (IOException ex) {
            disk.put("totalBytes", 0L);
            disk.put("freeBytes", 0L);
            disk.put("usedPercent", 0.0);
        }
        return disk;
    }

    private List<Path> listArchivePaths() {
        Path archiveDir = baseLogDir().resolve("archive");
        if (!Files.isDirectory(archiveDir)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(archiveDir)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".gz"))
                    .sorted(Comparator.comparingLong(this::lastModifiedSafe).reversed())
                    .toList();
        } catch (IOException ex) {
            return List.of();
        }
    }

    private Map<String, Object> describeFile(Path file) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("name", file.getFileName().toString());
        boolean exists = Files.exists(file) && Files.isRegularFile(file);
        info.put("exists", exists);
        if (exists) {
            try {
                info.put("sizeBytes", Files.size(file));
                info.put("lastModified", Files.getLastModifiedTime(file).toInstant().toString());
            } catch (IOException ex) {
                info.put("sizeBytes", 0L);
                info.put("lastModified", null);
            }
        } else {
            info.put("sizeBytes", 0L);
            info.put("lastModified", null);
        }
        return info;
    }

    private long lastModifiedSafe(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException ex) {
            return 0L;
        }
    }

    private LoadedEntries loadEntries(int maxRead) {
        Path base = baseLogDir();
        Path jsonFile = base.resolve("app-json.log");
        if (Files.exists(jsonFile) && Files.isRegularFile(jsonFile)) {
            return new LoadedEntries("app-json.log", parseJsonLog(jsonFile, maxRead));
        }
        Path plainFile = base.resolve("app.log");
        if (Files.exists(plainFile) && Files.isRegularFile(plainFile)) {
            return new LoadedEntries("app.log", parsePlainLog(plainFile, maxRead));
        }
        return new LoadedEntries("none", List.of());
    }

    private List<String> readTailLines(Path file, int maxLines, int maxBytes) {
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            long fileLength = raf.length();
            if (fileLength == 0L) {
                return List.of();
            }
            long minOffset = Math.max(0L, fileLength - maxBytes);
            long pos = fileLength;
            int newlineCount = 0;
            boolean skippedTrailingNewline = false;
            List<byte[]> chunks = new ArrayList<>();
            long totalRead = 0L;

            while (pos > minOffset && newlineCount <= maxLines) {
                int toRead = (int) Math.min(TAIL_CHUNK_SIZE, pos - minOffset);
                pos -= toRead;
                raf.seek(pos);
                byte[] buf = new byte[toRead];
                raf.readFully(buf);
                chunks.add(buf);
                totalRead += toRead;

                for (int i = buf.length - 1; i >= 0; i--) {
                    if (buf[i] == '\n') {
                        if (!skippedTrailingNewline && pos + i == fileLength - 1) {
                            skippedTrailingNewline = true;
                            continue;
                        }
                        newlineCount++;
                        if (newlineCount > maxLines) {
                            break;
                        }
                    }
                }
            }

            ByteArrayOutputStream combined = new ByteArrayOutputStream((int) totalRead);
            for (int i = chunks.size() - 1; i >= 0; i--) {
                byte[] chunk = chunks.get(i);
                combined.write(chunk, 0, chunk.length);
            }

            String text = combined.toString(StandardCharsets.UTF_8);
            if (pos > 0) {
                int firstNewline = text.indexOf('\n');
                if (firstNewline >= 0 && firstNewline + 1 < text.length()) {
                    text = text.substring(firstNewline + 1);
                }
            }

            String[] split = text.split("\\r?\\n");
            List<String> nonBlank = new ArrayList<>(Math.min(split.length, maxLines));
            for (String s : split) {
                if (s != null && !s.isBlank()) {
                    nonBlank.add(s);
                }
            }
            if (nonBlank.size() > maxLines) {
                return new ArrayList<>(nonBlank.subList(nonBlank.size() - maxLines, nonBlank.size()));
            }
            return nonBlank;
        } catch (IOException ex) {
            return List.of();
        }
    }

    private List<Map<String, Object>> parseJsonLog(Path file, int maxRead) {
        List<String> lines = readTailLines(file, maxRead, TAIL_MAX_BYTES);
        List<Map<String, Object>> parsed = new ArrayList<>(lines.size());
        for (String line : lines) {
            Map<String, Object> entry = parseJsonLine(line);
            parsed.add(entry != null ? entry : fallbackRawEntry(line));
        }
        return parsed;
    }

    private List<Map<String, Object>> parsePlainLog(Path file, int maxRead) {
        List<String> lines = readTailLines(file, maxRead, TAIL_MAX_BYTES);
        List<Map<String, Object>> parsed = new ArrayList<>(lines.size());
        for (String line : lines) {
            Map<String, Object> entry = parsePlainLine(line);
            if (entry != null) {
                parsed.add(entry);
            } else if (!parsed.isEmpty()) {
                Map<String, Object> prev = parsed.get(parsed.size() - 1);
                String existingEx = prev.get("exception") instanceof String s ? s + "\n" : "";
                prev.put("exception", existingEx + line);
                prev.put("hasException", true);
            }
        }
        return parsed;
    }

    private Map<String, Object> parseArchiveLine(String line) {
        String trimmed = line.trim();
        if (trimmed.startsWith("{")) {
            Map<String, Object> json = parseJsonLine(trimmed);
            if (json != null) {
                return json;
            }
        }
        return parsePlainLine(line);
    }

    private Map<String, Object> parseJsonLine(String line) {
        Map<String, Object> node = SimpleJson.parseObject(line);
        if (node == null) {
            return null;
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("timestamp", strOrDefault(node, "timestamp", ""));
        entry.put("level", strOrDefault(node, "level", "INFO"));
        entry.put("requestId", strOrDefault(node, "requestId", "system"));
        entry.put("clientIp", strOrDefault(node, "clientIp", "-"));
        entry.put("tenant", strOrDefault(node, "tenant", "default"));
        entry.put("user", strOrDefault(node, "user", "anonymous"));
        entry.put("logger", strOrDefault(node, "logger", ""));
        entry.put("thread", strOrDefault(node, "thread", ""));
        entry.put("message", strOrDefault(node, "message", ""));
        if (node.get("exception") instanceof String ex && !ex.isBlank()) {
            entry.put("exception", ex);
        }
        if (node.get("trace") instanceof Map<?, ?> traceMap) {
            entry.put("trace", traceMap);
        }
        return enrichEntry(entry);
    }

    private Map<String, Object> parsePlainLine(String line) {
        Matcher m = PLAIN_LOG_PATTERN.matcher(line);
        if (m.matches()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("timestamp", m.group(1));
            entry.put("level", m.group(2));
            entry.put("requestId", m.group(3));
            entry.put("clientIp", m.group(4));
            entry.put("tenant", m.group(5));
            entry.put("user", m.group(6));
            entry.put("logger", m.group(7));
            entry.put("thread", "");
            entry.put("message", m.group(8));
            return enrichEntry(entry);
        }
        Matcher legacy = PLAIN_LOG_LEGACY_PATTERN.matcher(line);
        if (legacy.matches()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("timestamp", legacy.group(1));
            entry.put("level", legacy.group(2));
            entry.put("requestId", legacy.group(3));
            entry.put("clientIp", "-");
            entry.put("tenant", legacy.group(4));
            entry.put("user", legacy.group(5));
            entry.put("logger", legacy.group(6));
            entry.put("thread", "");
            entry.put("message", legacy.group(7));
            return enrichEntry(entry);
        }
        return null;
    }

    private Map<String, Object> fallbackRawEntry(String line) {
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("timestamp", "");
        fallback.put("level", "INFO");
        fallback.put("requestId", "system");
        fallback.put("clientIp", "-");
        fallback.put("tenant", "default");
        fallback.put("user", "anonymous");
        fallback.put("logger", "raw");
        fallback.put("thread", "");
        fallback.put("message", line);
        return enrichEntry(fallback);
    }

    private Map<String, Object> enrichEntry(Map<String, Object> entry) {
        boolean hasEx = entry.get("exception") instanceof String s && !s.isBlank();
        entry.put("hasException", hasEx);

        String message = String.valueOf(entry.getOrDefault("message", ""));
        Matcher m = HTTP_ACCESS_PATTERN.matcher(message);
        if (m.matches()) {
            String method = m.group(1);
            String uri = m.group(2);
            int status = Integer.parseInt(m.group(3));
            long durationMs = Long.parseLong(m.group(4));
            entry.put("httpMethod", method);
            entry.put("httpUri", uri);
            entry.put("httpStatus", status);
            entry.put("statusGroup", (status / 100) + "xx");
            entry.put("durationMs", durationMs);
        }
        return entry;
    }

    private boolean isQuietSelfEntry(Map<String, Object> entry) {
        if (entry.get("httpStatus") instanceof Integer status && status >= 400) {
            return false;
        }
        String level = String.valueOf(entry.getOrDefault("level", "INFO")).toUpperCase(Locale.ENGLISH);
        if ("ERROR".equals(level) || "WARN".equals(level)) {
            return false;
        }
        String base = properties.normalizedBasePath();
        if (entry.get("httpUri") instanceof String uri) {
            if (uri.equals(base) || uri.startsWith(base + "/") || uri.contains(base + "/api/")) {
                return true;
            }
        }
        String msg = String.valueOf(entry.getOrDefault("message", ""));
        return msg.contains(base + "/api/");
    }

    private static String strOrDefault(Map<String, Object> map, String key, String fallback) {
        Object v = map.get(key);
        return v == null ? fallback : String.valueOf(v);
    }

    private Set<String> normalizeLevels(String level) {
        if (level == null || level.isBlank() || "ALL".equalsIgnoreCase(level.trim())) {
            return Set.of();
        }
        Set<String> set = new LinkedHashSet<>();
        for (String part : level.split(",")) {
            String token = part.trim().toUpperCase(Locale.ENGLISH);
            if (!token.isEmpty() && !"ALL".equals(token)) {
                set.add(token);
            }
        }
        return set;
    }

    private String normalizeLower(String value) {
        return (value != null && !value.isBlank()) ? value.trim().toLowerCase(Locale.ENGLISH) : null;
    }

    private String normalizeUpper(String value) {
        return (value != null && !value.isBlank() && !"ALL".equalsIgnoreCase(value.trim()))
                ? value.trim().toUpperCase(Locale.ENGLISH)
                : null;
    }

    private Instant parseOptionalInstant(String raw) {
        return (raw == null || raw.isBlank()) ? null : parseTimestampInstant(raw.trim());
    }

    private Instant parseTimestampInstant(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(raw);
        } catch (Exception ignored) {
        }
        try {
            return LocalDateTime.parse(raw, PLAIN_TS_FORMATTER).atZone(ZoneId.systemDefault()).toInstant();
        } catch (Exception ignored) {
        }
        try {
            return LocalDateTime.parse(raw).atZone(ZoneId.systemDefault()).toInstant();
        } catch (Exception ignored) {
            return null;
        }
    }

    private boolean containsIgnoreCase(Object value, String needleLower) {
        return value != null && String.valueOf(value).toLowerCase(Locale.ENGLISH).contains(needleLower);
    }

    private boolean matchesSearch(Map<String, Object> entry, String needleLower) {
        return containsIgnoreCase(entry.get("message"), needleLower)
                || containsIgnoreCase(entry.get("requestId"), needleLower)
                || containsIgnoreCase(entry.get("clientIp"), needleLower)
                || containsIgnoreCase(entry.get("user"), needleLower)
                || containsIgnoreCase(entry.get("tenant"), needleLower)
                || containsIgnoreCase(entry.get("logger"), needleLower)
                || containsIgnoreCase(entry.get("httpUri"), needleLower)
                || containsIgnoreCase(entry.get("httpMethod"), needleLower)
                || containsIgnoreCase(entry.get("exception"), needleLower);
    }

    private int clampLines(Integer lines, int max) {
        if (lines == null) {
            return Math.min(200, max);
        }
        return Math.max(MIN_LINES, Math.min(max, lines));
    }

    private double roundOneDecimal(double val) {
        return Math.round(val * 10.0) / 10.0;
    }

    private BufferedReader openLogReader(Path file, boolean isGzip) throws IOException {
        if (isGzip) {
            return new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(file)), StandardCharsets.UTF_8));
        }
        return Files.newBufferedReader(file, StandardCharsets.UTF_8);
    }

    private List<Path> resolveRangeSources(Instant fromInstant, Instant toInstant) {
        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        LocalDate minDate = fromInstant != null ? minDateAcrossZones(fromInstant) : today.minusDays(30);
        LocalDate maxDate = toInstant != null ? maxDateAcrossZones(toInstant) : today.plusDays(1);

        Map<LocalDate, List<DatedArchive>> jsonByDate = new TreeMap<>();
        Map<LocalDate, List<DatedArchive>> plainByDate = new TreeMap<>();

        Path archiveDir = baseLogDir().resolve("archive");
        if (Files.isDirectory(archiveDir)) {
            try (Stream<Path> stream = Files.list(archiveDir)) {
                stream.filter(Files::isRegularFile).forEach(p -> {
                    Matcher m = DATED_ARCHIVE_PATTERN.matcher(p.getFileName().toString());
                    if (!m.matches()) {
                        return;
                    }
                    LocalDate fileDate;
                    try {
                        fileDate = LocalDate.parse(m.group(2));
                    } catch (Exception ignored) {
                        return;
                    }
                    if (fileDate.isBefore(minDate) || fileDate.isAfter(maxDate)) {
                        return;
                    }
                    String prefix = m.group(1);
                    DatedArchive entry = new DatedArchive(fileDate, Integer.parseInt(m.group(3)), p);
                    if ("app-json".equals(prefix)) {
                        jsonByDate.computeIfAbsent(fileDate, k -> new ArrayList<>()).add(entry);
                    } else {
                        plainByDate.computeIfAbsent(fileDate, k -> new ArrayList<>()).add(entry);
                    }
                });
            } catch (IOException ignored) {
            }
        }

        Set<LocalDate> matchedDates = new TreeSet<>();
        matchedDates.addAll(jsonByDate.keySet());
        matchedDates.addAll(plainByDate.keySet());

        List<Path> sources = new ArrayList<>();
        for (LocalDate d : matchedDates) {
            List<DatedArchive> chosen = jsonByDate.containsKey(d) ? jsonByDate.get(d) : plainByDate.get(d);
            chosen.sort(Comparator.comparingInt(DatedArchive::rollIndex));
            for (DatedArchive da : chosen) {
                sources.add(da.path());
            }
        }

        boolean includeActive = toInstant == null || !maxDate.isBefore(today) || sources.isEmpty();
        if (includeActive) {
            Path base = baseLogDir();
            Path jsonFile = base.resolve("app-json.log");
            Path plainFile = base.resolve("app.log");
            if (Files.exists(jsonFile) && Files.isRegularFile(jsonFile)) {
                sources.add(jsonFile);
            } else if (Files.exists(plainFile) && Files.isRegularFile(plainFile)) {
                sources.add(plainFile);
            }
        }
        return sources;
    }

    private LocalDate minDateAcrossZones(Instant instant) {
        LocalDate utc = instant.atZone(ZoneOffset.UTC).toLocalDate();
        LocalDate local = instant.atZone(ZoneId.systemDefault()).toLocalDate();
        return utc.isBefore(local) ? utc : local;
    }

    private LocalDate maxDateAcrossZones(Instant instant) {
        LocalDate utc = instant.atZone(ZoneOffset.UTC).toLocalDate();
        LocalDate local = instant.atZone(ZoneId.systemDefault()).toLocalDate();
        return utc.isAfter(local) ? utc : local;
    }

    private String extractTimestampFast(String line) {
        if (line.isEmpty()) {
            return null;
        }
        char first = line.charAt(0);
        if (first == '{' || (first == ' ' && line.trim().startsWith("{"))) {
            int keyIdx = line.indexOf("\"timestamp\"");
            if (keyIdx < 0) return null;
            int colonIdx = line.indexOf(':', keyIdx + 11);
            if (colonIdx < 0) return null;
            int q1 = line.indexOf('"', colonIdx + 1);
            if (q1 < 0) return null;
            int q2 = line.indexOf('"', q1 + 1);
            if (q2 <= q1 + 1) return null;
            return line.substring(q1 + 1, q2);
        }
        if (line.length() >= 23
                && Character.isDigit(line.charAt(0))
                && line.charAt(4) == '-' && line.charAt(7) == '-'
                && line.charAt(10) == ' ' && line.charAt(13) == ':'
                && line.charAt(16) == ':' && line.charAt(19) == '.') {
            return line.substring(0, 23);
        }
        return null;
    }

    private void accumulateFacets(
            Map<String, Object> entry,
            Map<String, Integer> levelCounts,
            Map<String, Integer> statusCounts,
            Set<String> tenantSet,
            Set<String> loggerSet,
            Set<String> methodSet,
            int[] counters
    ) {
        String lvl = String.valueOf(entry.getOrDefault("level", "INFO")).toUpperCase(Locale.ENGLISH);
        levelCounts.merge(lvl, 1, Integer::sum);

        String t = String.valueOf(entry.getOrDefault("tenant", "")).trim();
        if (!t.isEmpty()) tenantSet.add(t);
        String lg = String.valueOf(entry.getOrDefault("logger", "")).trim();
        if (!lg.isEmpty()) loggerSet.add(lg);
        if (entry.get("httpMethod") instanceof String m && !m.isBlank()) methodSet.add(m);
        if (entry.get("statusGroup") instanceof String sg && statusCounts.containsKey(sg)) {
            statusCounts.merge(sg, 1, Integer::sum);
        }
        if (Boolean.TRUE.equals(entry.get("hasException"))) counters[0]++;
        if (entry.get("durationMs") instanceof Long dur && dur >= properties.getSlowThresholdMs()) counters[1]++;
    }

    private boolean matchesFilters(
            Map<String, Object> entry,
            Set<String> levelFilters,
            String reqFilter,
            String userFilter,
            String ipFilter,
            String tenantFilter,
            String loggerFilter,
            String methodFilter,
            String statusGroupFilter,
            Long minDurationMs,
            Boolean hasException,
            Instant fromInstant,
            Instant toInstant,
            String searchFilter
    ) {
        if (!levelFilters.isEmpty()) {
            String entryLvl = String.valueOf(entry.getOrDefault("level", "INFO")).toUpperCase(Locale.ENGLISH);
            if (!levelFilters.contains(entryLvl)) return false;
        }
        if (reqFilter != null && !containsIgnoreCase(entry.get("requestId"), reqFilter)) return false;
        if (userFilter != null && !containsIgnoreCase(entry.get("user"), userFilter)) return false;
        if (ipFilter != null && !containsIgnoreCase(entry.get("clientIp"), ipFilter)) return false;
        if (tenantFilter != null && !tenantFilter.equalsIgnoreCase(String.valueOf(entry.getOrDefault("tenant", "")))) return false;
        if (loggerFilter != null && !containsIgnoreCase(entry.get("logger"), loggerFilter)) return false;
        if (methodFilter != null && !methodFilter.equals(String.valueOf(entry.getOrDefault("httpMethod", "")))) return false;
        if (statusGroupFilter != null && !statusGroupFilter.equalsIgnoreCase(String.valueOf(entry.getOrDefault("statusGroup", "")))) return false;
        if (minDurationMs != null && minDurationMs > 0) {
            if (!(entry.get("durationMs") instanceof Long dur) || dur < minDurationMs) return false;
        }
        if (Boolean.TRUE.equals(hasException) && !Boolean.TRUE.equals(entry.get("hasException"))) return false;
        if (Boolean.FALSE.equals(hasException) && Boolean.TRUE.equals(entry.get("hasException"))) return false;
        if (fromInstant != null || toInstant != null) {
            Instant entryTs = parseTimestampInstant(String.valueOf(entry.getOrDefault("timestamp", "")));
            if (entryTs == null) return false;
            if (fromInstant != null && entryTs.isBefore(fromInstant)) return false;
            if (toInstant != null && entryTs.isAfter(toInstant)) return false;
        }
        if (searchFilter != null && !matchesSearch(entry, searchFilter)) return false;
        return true;
    }

    private record LoadedEntries(String source, List<Map<String, Object>> entries) {
    }

    private record DatedArchive(LocalDate date, int rollIndex, Path path) {
    }
}

package io.github.iamkhs.traceboard.service;

import io.github.iamkhs.traceboard.TraceboardProperties;
import io.github.iamkhs.traceboard.logging.LogEntryParser;
import io.github.iamkhs.traceboard.logging.LogTailReader;
import io.github.iamkhs.traceboard.web.TraceboardApiException;
import org.springframework.http.HttpStatus;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Executes bounded recent-tail and historical gzip range log queries with multi-facet aggregation.
 */
public class TraceboardLogQueryService {

    private static final int MIN_LINES = 1;
    private static final int MAX_LINES = 1000;
    private static final int MAX_RANGE_SCAN_LINES = 200_000;
    private static final long MAX_RANGE_SCAN_MS = 3_000L;

    private final TraceboardProperties properties;
    private final LogTailReader tailReader;
    private final LogEntryParser entryParser;
    private final TraceboardArchiveService archiveService;

    public TraceboardLogQueryService(
            TraceboardProperties properties,
            LogTailReader tailReader,
            LogEntryParser entryParser,
            TraceboardArchiveService archiveService
    ) {
        this.properties = properties;
        this.tailReader = tailReader;
        this.entryParser = entryParser;
        this.archiveService = archiveService;
    }

    public Map<String, Object> queryEntries(LogQuery query) {
        int limit = clampLines(query.lines(), MAX_LINES);
        boolean hideMonitor = query.excludeMonitor() == null || query.excludeMonitor();

        Set<String> levelFilters = normalizeLevels(query.level());
        String searchFilter = normalizeLower(query.search());
        String reqFilter = normalizeLower(query.requestId());
        String userFilter = normalizeLower(query.user());
        String ipFilter = normalizeLower(query.clientIp());
        String tenantFilter = normalizeLower(query.tenant());
        String loggerFilter = normalizeLower(query.logger());
        String methodFilter = normalizeUpper(query.httpMethod());
        String statusGroupFilter = normalizeLower(query.statusGroup());
        Instant fromInstant = entryParser.parseOptionalInstant(query.from());
        Instant toInstant = entryParser.parseOptionalInstant(query.to());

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

        Path baseDir = archiveService.baseLogDir();
        String basePath = properties.normalizedBasePath();

        boolean isRangeMode = fromInstant != null || toInstant != null;
        LogEntryParser.LoadedEntries tailCandidate = null;
        if (!isRangeMode) {
            tailCandidate = entryParser.loadRecentEntries(baseDir, MAX_LINES * 3);
        } else if (toInstant == null && fromInstant != null) {
            LogEntryParser.LoadedEntries probe = entryParser.loadRecentEntries(baseDir, MAX_LINES * 3);
            if (!probe.entries().isEmpty()) {
                Instant oldestTs = entryParser.parseTimestampInstant(
                        String.valueOf(probe.entries().get(0).getOrDefault("timestamp", "")));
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
            LogEntryParser.LoadedEntries loaded = tailCandidate != null
                    ? tailCandidate
                    : entryParser.loadRecentEntries(baseDir, MAX_LINES * 3);
            sourceLabel = loaded.source();
            sourcesSearched = List.of(loaded.source());
            scannedLines = loaded.entries().size();

            List<Map<String, Object>> matched = new ArrayList<>();
            for (Map<String, Object> entry : loaded.entries()) {
                if (hideMonitor && entryParser.isQuietSelfEntry(entry, basePath)) {
                    continue;
                }
                accumulateFacets(entry, levelCounts, statusCounts, tenantSet, loggerSet, methodSet, counters);
                if (matchesFilters(entry, levelFilters, reqFilter, userFilter, ipFilter, tenantFilter,
                        loggerFilter, methodFilter, statusGroupFilter, query.minDurationMs(), query.hasException(),
                        fromInstant, toInstant, searchFilter)) {
                    matched.add(entry);
                }
            }
            totalMatched = matched.size();
            int fromIndex = Math.max(0, matched.size() - limit);
            tail = new ArrayList<>(matched.subList(fromIndex, matched.size()));
            Collections.reverse(tail);
        } else {
            List<Path> candidateSources = archiveService.resolveRangeSources(fromInstant, toInstant);
            sourcesSearched = new ArrayList<>(candidateSources.size());
            Deque<Map<String, Object>> ring = new ArrayDeque<>(limit);
            long deadlineNanos = System.nanoTime() + MAX_RANGE_SCAN_MS * 1_000_000L;
            scannedLines = 0;

            outer:
            for (Path sourceFile : candidateSources) {
                sourcesSearched.add(sourceFile.getFileName().toString());
                boolean isGzip = sourceFile.getFileName().toString().endsWith(".gz");
                try (BufferedReader reader = tailReader.openLogReader(sourceFile, isGzip)) {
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

                        String fastTsRaw = entryParser.extractTimestampFast(line);
                        if (fastTsRaw != null) {
                            Instant fastTs = entryParser.parseTimestampInstant(fastTsRaw);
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

                        Map<String, Object> entry = entryParser.parseArchiveLine(line);
                        if (entry == null) {
                            if (lastPlainEntry != null) {
                                String existing = lastPlainEntry.get("exception") instanceof String s ? s + "\n" : "";
                                lastPlainEntry.put("exception", existing + line);
                                lastPlainEntry.put("hasException", true);
                            }
                            continue;
                        }
                        lastPlainEntry = entry;

                        Instant entryTs = entryParser.parseTimestampInstant(
                                String.valueOf(entry.getOrDefault("timestamp", "")));
                        if (entryTs == null) {
                            continue;
                        }
                        if (fromInstant != null && entryTs.isBefore(fromInstant)) {
                            continue;
                        }
                        if (toInstant != null && entryTs.isAfter(toInstant)) {
                            break;
                        }

                        if (hideMonitor && entryParser.isQuietSelfEntry(entry, basePath)) {
                            continue;
                        }
                        accumulateFacets(entry, levelCounts, statusCounts, tenantSet, loggerSet, methodSet, counters);
                        if (matchesFilters(entry, levelFilters, reqFilter, userFilter, ipFilter, tenantFilter,
                                loggerFilter, methodFilter, statusGroupFilter, query.minDurationMs(), query.hasException(),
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
        return payload;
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
        if (reqFilter != null && !entryParser.containsIgnoreCase(entry.get("requestId"), reqFilter)) return false;
        if (userFilter != null && !entryParser.containsIgnoreCase(entry.get("user"), userFilter)) return false;
        if (ipFilter != null && !entryParser.containsIgnoreCase(entry.get("clientIp"), ipFilter)) return false;
        if (tenantFilter != null && !tenantFilter.equalsIgnoreCase(String.valueOf(entry.getOrDefault("tenant", "")))) return false;
        if (loggerFilter != null && !entryParser.containsIgnoreCase(entry.get("logger"), loggerFilter)) return false;
        if (methodFilter != null && !methodFilter.equals(String.valueOf(entry.getOrDefault("httpMethod", "")))) return false;
        if (statusGroupFilter != null && !statusGroupFilter.equalsIgnoreCase(String.valueOf(entry.getOrDefault("statusGroup", "")))) return false;
        if (minDurationMs != null && minDurationMs > 0) {
            if (!(entry.get("durationMs") instanceof Long dur) || dur < minDurationMs) return false;
        }
        if (Boolean.TRUE.equals(hasException) && !Boolean.TRUE.equals(entry.get("hasException"))) return false;
        if (Boolean.FALSE.equals(hasException) && Boolean.TRUE.equals(entry.get("hasException"))) return false;
        if (fromInstant != null || toInstant != null) {
            Instant entryTs = entryParser.parseTimestampInstant(String.valueOf(entry.getOrDefault("timestamp", "")));
            if (entryTs == null) return false;
            if (fromInstant != null && entryTs.isBefore(fromInstant)) return false;
            if (toInstant != null && entryTs.isAfter(toInstant)) return false;
        }
        if (searchFilter != null && !entryParser.matchesSearch(entry, searchFilter)) return false;
        return true;
    }

    private static Set<String> normalizeLevels(String level) {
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

    private static String normalizeLower(String value) {
        return (value != null && !value.isBlank()) ? value.trim().toLowerCase(Locale.ENGLISH) : null;
    }

    private static String normalizeUpper(String value) {
        return (value != null && !value.isBlank() && !"ALL".equalsIgnoreCase(value.trim()))
                ? value.trim().toUpperCase(Locale.ENGLISH)
                : null;
    }

    private static int clampLines(Integer lines, int max) {
        if (lines == null) {
            return Math.min(200, max);
        }
        return Math.max(MIN_LINES, Math.min(max, lines));
    }

    public record LogQuery(
            String level,
            String search,
            String requestId,
            String user,
            String clientIp,
            String tenant,
            String logger,
            String httpMethod,
            String statusGroup,
            Long minDurationMs,
            Boolean hasException,
            Boolean excludeMonitor,
            String from,
            String to,
            Integer lines
    ) {
    }
}

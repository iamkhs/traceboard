package io.github.iamkhs.traceboard.tracing;

import io.github.iamkhs.traceboard.json.SimpleJson;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Thread-safe, lazily allocated, bounded ThreadLocal per-request latency tracer.
 * <p>
 * Collects SQL counts, DB time, masked top slow SQL patterns, and top slow {@code @Service} spans
 * with zero JSON, map, or list allocation on fast non-DB requests.
 */
public final class RequestTraceContext {

    public static final String MDC_TRACE = "trace";
    public static final int DEFAULT_N_PLUS_ONE_TOTAL_THRESHOLD = 15;
    public static final int DEFAULT_N_PLUS_ONE_REPEAT_THRESHOLD = 5;

    private static final int MAX_UNIQUE_QUERIES = 64;
    private static final int MAX_SPANS = 32;
    private static final int MAX_TOP_ITEMS = 5;
    private static final int MAX_SQL_LENGTH = 220;

    private static final ThreadLocal<RequestTraceContext> HOLDER = new ThreadLocal<>();

    private final int nPlusOneTotalThreshold;
    private final int nPlusOneRepeatThreshold;

    private int sqlCount = 0;
    private long dbTimeNanos = 0L;
    private int maxSingleQueryCount = 0;
    private Map<String, SqlStats> queryStats;
    private List<SpanStat> spans;

    private RequestTraceContext(int nPlusOneTotalThreshold, int nPlusOneRepeatThreshold) {
        this.nPlusOneTotalThreshold = Math.max(1, nPlusOneTotalThreshold);
        this.nPlusOneRepeatThreshold = Math.max(2, nPlusOneRepeatThreshold);
    }

    public static RequestTraceContext start() {
        return start(DEFAULT_N_PLUS_ONE_TOTAL_THRESHOLD, DEFAULT_N_PLUS_ONE_REPEAT_THRESHOLD);
    }

    public static RequestTraceContext start(int nPlusOneTotalThreshold, int nPlusOneRepeatThreshold) {
        RequestTraceContext ctx = new RequestTraceContext(nPlusOneTotalThreshold, nPlusOneRepeatThreshold);
        HOLDER.set(ctx);
        return ctx;
    }

    public static RequestTraceContext current() {
        return HOLDER.get();
    }

    /**
     * Attaches the given context to the current thread (for async propagation) and returns the previous one.
     */
    public static RequestTraceContext attach(RequestTraceContext ctx) {
        RequestTraceContext prev = HOLDER.get();
        if (ctx == null) {
            HOLDER.remove();
        } else {
            HOLDER.set(ctx);
        }
        return prev;
    }

    public static void clear() {
        HOLDER.remove();
    }

    public synchronized void recordSql(String rawSql, long elapsedNanos) {
        long safeNanos = Math.max(0L, elapsedNanos);
        sqlCount++;
        dbTimeNanos += safeNanos;

        if (queryStats == null) {
            queryStats = new LinkedHashMap<>(8);
        }
        String normalized = normalizeAndMaskSql(rawSql);
        SqlStats stats = queryStats.get(normalized);
        if (stats == null) {
            if (queryStats.size() >= MAX_UNIQUE_QUERIES) {
                String victimKey = findLowestImpactQueryKey(safeNanos);
                if (victimKey == null) {
                    return;
                }
                queryStats.remove(victimKey);
            }
            stats = new SqlStats(normalized);
            queryStats.put(normalized, stats);
        }
        stats.count++;
        stats.totalNanos += safeNanos;
        if (safeNanos > stats.maxNanos) {
            stats.maxNanos = safeNanos;
        }
        if (stats.count > maxSingleQueryCount) {
            maxSingleQueryCount = stats.count;
        }
    }

    /**
     * Bounded top-K span collection: keeps the slowest {@code MAX_SPANS} spans
     * instead of dropping slow spans that occur after the first 32 fast spans.
     */
    public synchronized void recordSpan(String name, long elapsedNanos) {
        long durationMs = elapsedNanos / 1_000_000L;
        if (durationMs < 1L) {
            return;
        }
        if (spans == null) {
            spans = new ArrayList<>(8);
        }
        SpanStat candidate = new SpanStat(name != null ? name : "unknown", durationMs);
        if (spans.size() < MAX_SPANS) {
            spans.add(candidate);
            return;
        }
        int minIdx = -1;
        long minMs = durationMs;
        for (int i = 0; i < spans.size(); i++) {
            long ms = spans.get(i).ms();
            if (ms < minMs) {
                minMs = ms;
                minIdx = i;
            }
        }
        if (minIdx >= 0) {
            spans.set(minIdx, candidate);
        }
    }

    public synchronized int getSqlCount() {
        return sqlCount;
    }

    public synchronized long getDbTimeMs() {
        return dbTimeNanos / 1_000_000L;
    }

    public synchronized boolean isNPlusOneSuspected() {
        return sqlCount >= nPlusOneTotalThreshold || maxSingleQueryCount >= nPlusOneRepeatThreshold;
    }

    public synchronized String toJson(long totalMs) {
        long safeTotalMs = Math.max(0L, totalMs);
        long dbMs = dbTimeNanos / 1_000_000L;
        long appMs = Math.max(0L, safeTotalMs - dbMs);

        List<SpanStat> topSpans;
        if (spans == null || spans.isEmpty()) {
            topSpans = List.of();
        } else {
            topSpans = new ArrayList<>(spans);
            topSpans.sort(Comparator.comparingLong(SpanStat::ms).reversed());
            if (topSpans.size() > MAX_TOP_ITEMS) {
                topSpans = topSpans.subList(0, MAX_TOP_ITEMS);
            }
        }

        List<SqlStats> topQueries;
        if (queryStats == null || queryStats.isEmpty()) {
            topQueries = List.of();
        } else {
            topQueries = new ArrayList<>(queryStats.values());
            topQueries.sort(Comparator.comparingLong((SqlStats q) -> q.totalNanos).reversed());
            if (topQueries.size() > MAX_TOP_ITEMS) {
                topQueries = topQueries.subList(0, MAX_TOP_ITEMS);
            }
        }

        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"totalMs\":").append(safeTotalMs)
                .append(",\"dbMs\":").append(dbMs)
                .append(",\"appMs\":").append(appMs)
                .append(",\"sqlCount\":").append(sqlCount)
                .append(",\"nPlusOneSuspected\":").append(isNPlusOneSuspected())
                .append(",\"topSpans\":[");

        for (int i = 0; i < topSpans.size(); i++) {
            if (i > 0) sb.append(',');
            SpanStat s = topSpans.get(i);
            sb.append("{\"name\":\"");
            SimpleJson.appendEscaped(sb, s.name());
            sb.append("\",\"ms\":").append(s.ms()).append('}');
        }

        sb.append("],\"topQueries\":[");
        for (int i = 0; i < topQueries.size(); i++) {
            if (i > 0) sb.append(',');
            SqlStats q = topQueries.get(i);
            sb.append("{\"count\":").append(q.count)
                    .append(",\"totalMs\":").append(q.totalNanos / 1_000_000L)
                    .append(",\"maxMs\":").append(q.maxNanos / 1_000_000L)
                    .append(",\"sql\":\"");
            SimpleJson.appendEscaped(sb, q.sql);
            sb.append("\"}");
        }
        sb.append("]}");
        return sb.toString();
    }

    private String findLowestImpactQueryKey(long candidateNanos) {
        String victim = null;
        long lowestNanos = candidateNanos;
        for (Map.Entry<String, SqlStats> entry : queryStats.entrySet()) {
            SqlStats q = entry.getValue();
            if (q.count == 1 && q.totalNanos < lowestNanos) {
                lowestNanos = q.totalNanos;
                victim = entry.getKey();
            }
        }
        return victim;
    }

    /**
     * Single-pass, zero-regex SQL whitespace normalizer and single-quoted string literal redactor.
     * Masks raw string literals ({@code 'alice@example.com'} -> {@code '?'}) to prevent PII leaks.
     */
    static String normalizeAndMaskSql(String rawSql) {
        if (rawSql == null || rawSql.isBlank()) {
            return "<unknown sql>";
        }
        int len = rawSql.length();
        StringBuilder sb = new StringBuilder(Math.min(len, MAX_SQL_LENGTH + 4));
        boolean prevWs = true;
        boolean inQuote = false;
        boolean truncated = false;

        for (int i = 0; i < len; i++) {
            char c = rawSql.charAt(i);
            if (inQuote) {
                if (c == '\'') {
                    if (i + 1 < len && rawSql.charAt(i + 1) == '\'') {
                        i++; // escaped ''
                    } else {
                        inQuote = false;
                        if (sb.length() < MAX_SQL_LENGTH) {
                            sb.append('\'');
                        }
                    }
                }
                continue;
            }
            if (c == '\'') {
                if (sb.length() + 2 > MAX_SQL_LENGTH) {
                    truncated = true;
                    break;
                }
                sb.append("'?").append("");
                inQuote = true;
                prevWs = false;
                continue;
            }
            if (Character.isWhitespace(c)) {
                if (!prevWs) {
                    if (sb.length() >= MAX_SQL_LENGTH) {
                        truncated = true;
                        break;
                    }
                    sb.append(' ');
                    prevWs = true;
                }
            } else {
                if (sb.length() >= MAX_SQL_LENGTH) {
                    truncated = true;
                    break;
                }
                sb.append(c);
                prevWs = false;
            }
        }
        if (inQuote && sb.length() < MAX_SQL_LENGTH) {
            sb.append('\'');
        }
        while (!sb.isEmpty() && sb.charAt(sb.length() - 1) == ' ') {
            sb.setLength(sb.length() - 1);
        }
        if (sb.isEmpty()) {
            return "<unknown sql>";
        }
        if (truncated) {
            sb.append("...");
        }
        return sb.toString();
    }

    private static final class SqlStats {
        private final String sql;
        private int count;
        private long totalNanos;
        private long maxNanos;

        private SqlStats(String sql) {
            this.sql = sql;
        }
    }

    private record SpanStat(String name, long ms) {
    }
}

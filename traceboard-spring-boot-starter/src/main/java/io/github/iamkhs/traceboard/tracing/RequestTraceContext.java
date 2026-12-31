package io.github.iamkhs.traceboard.tracing;

import io.github.iamkhs.traceboard.json.SimpleJson;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Bounded ThreadLocal per-request latency tracer.
 * Collects SQL counts, DB time, top slow SQL patterns, and top slow {@code @Service} spans
 * with zero JSON allocation on fast requests.
 */
public final class RequestTraceContext {

    public static final String MDC_TRACE = "trace";
    public static final int DEFAULT_N_PLUS_ONE_TOTAL_THRESHOLD = 15;
    public static final int DEFAULT_N_PLUS_ONE_REPEAT_THRESHOLD = 5;

    private static final int MAX_UNIQUE_QUERIES = 64;
    private static final int MAX_SPANS = 32;
    private static final int MAX_TOP_ITEMS = 5;
    private static final int MAX_SQL_LENGTH = 220;
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private static final ThreadLocal<RequestTraceContext> HOLDER = new ThreadLocal<>();

    private final int nPlusOneTotalThreshold;
    private final int nPlusOneRepeatThreshold;

    private int sqlCount = 0;
    private long dbTimeNanos = 0L;
    private int maxSingleQueryCount = 0;
    private final Map<String, SqlStats> queryStats = new LinkedHashMap<>();
    private final List<SpanStat> spans = new ArrayList<>();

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

    public static void clear() {
        HOLDER.remove();
    }

    public void recordSql(String rawSql, long elapsedNanos) {
        long safeNanos = Math.max(0L, elapsedNanos);
        sqlCount++;
        dbTimeNanos += safeNanos;

        String normalized = normalizeSql(rawSql);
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
    public void recordSpan(String name, long elapsedNanos) {
        long durationMs = elapsedNanos / 1_000_000L;
        if (durationMs < 1L) {
            return;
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

    public int getSqlCount() {
        return sqlCount;
    }

    public long getDbTimeMs() {
        return dbTimeNanos / 1_000_000L;
    }

    public boolean isNPlusOneSuspected() {
        return sqlCount >= nPlusOneTotalThreshold || maxSingleQueryCount >= nPlusOneRepeatThreshold;
    }

    public String toJson(long totalMs) {
        long safeTotalMs = Math.max(0L, totalMs);
        long dbMs = getDbTimeMs();
        long appMs = Math.max(0L, safeTotalMs - dbMs);

        List<SpanStat> topSpans = new ArrayList<>(spans);
        topSpans.sort(Comparator.comparingLong(SpanStat::ms).reversed());
        if (topSpans.size() > MAX_TOP_ITEMS) {
            topSpans = topSpans.subList(0, MAX_TOP_ITEMS);
        }

        List<SqlStats> topQueries = new ArrayList<>(queryStats.values());
        topQueries.sort(Comparator.comparingLong((SqlStats q) -> q.totalNanos).reversed());
        if (topQueries.size() > MAX_TOP_ITEMS) {
            topQueries = topQueries.subList(0, MAX_TOP_ITEMS);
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

    private static String normalizeSql(String rawSql) {
        if (rawSql == null || rawSql.isBlank()) {
            return "<unknown sql>";
        }
        String collapsed = WHITESPACE.matcher(rawSql.trim()).replaceAll(" ");
        if (collapsed.length() > MAX_SQL_LENGTH) {
            return collapsed.substring(0, MAX_SQL_LENGTH) + "...";
        }
        return collapsed;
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

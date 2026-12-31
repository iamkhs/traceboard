package io.github.iamkhs.traceboard.tracing;

import io.github.iamkhs.traceboard.json.SimpleJson;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestTraceContextTest {

    @AfterEach
    void tearDown() {
        RequestTraceContext.clear();
    }

    @Test
    void detectsNPlusOneAndSerializesValidJson() {
        RequestTraceContext ctx = RequestTraceContext.start();
        for (int i = 0; i < 6; i++) {
            ctx.recordSql("select   * from orders where id = ?", 5_000_000L);
        }
        ctx.recordSpan("OrderService.getAll", 40_000_000L);

        assertEquals(6, ctx.getSqlCount());
        assertTrue(ctx.isNPlusOneSuspected());

        Map<String, Object> parsed = SimpleJson.parseObject(ctx.toJson(80));
        assertEquals(80L, parsed.get("totalMs"));
        assertEquals(30L, parsed.get("dbMs"));
        assertEquals(50L, parsed.get("appMs"));
        assertEquals(6L, parsed.get("sqlCount"));
        assertEquals(Boolean.TRUE, parsed.get("nPlusOneSuspected"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void retainsSlowestSpanEvenAfterThirtyTwoFastSpans() {
        RequestTraceContext ctx = RequestTraceContext.start();
        for (int i = 0; i < 32; i++) {
            ctx.recordSpan("FastService.op" + i, 2_000_000L);
        }
        ctx.recordSpan("SlowService.bottleneck", 900_000_000L);

        Map<String, Object> parsed = SimpleJson.parseObject(ctx.toJson(950));
        List<Map<String, Object>> topSpans = (List<Map<String, Object>>) parsed.get("topSpans");
        assertEquals("SlowService.bottleneck", topSpans.get(0).get("name"));
        assertEquals(900L, topSpans.get(0).get("ms"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void retainsSlowSqlPatternAfterSixtyFourFastUniqueQueries() {
        RequestTraceContext ctx = RequestTraceContext.start();
        for (int i = 0; i < 64; i++) {
            ctx.recordSql("select * from t" + i, 1_000_000L);
        }
        ctx.recordSql("select * from slow_report_table", 420_000_000L);

        assertEquals(65, ctx.getSqlCount());
        Map<String, Object> parsed = SimpleJson.parseObject(ctx.toJson(500));
        List<Map<String, Object>> topQueries = (List<Map<String, Object>>) parsed.get("topQueries");
        assertEquals("select * from slow_report_table", topQueries.get(0).get("sql"));
        assertEquals(420L, topQueries.get(0).get("totalMs"));
    }

    @Test
    void supportsConfigurableNPlusOneThresholds() {
        RequestTraceContext ctx = RequestTraceContext.start(30, 10);
        for (int i = 0; i < 20; i++) {
            ctx.recordSql("select * from distinct_" + i, 1_000_000L);
        }
        assertFalse(ctx.isNPlusOneSuspected());
    }

    @Test
    void packageBoundaryMatcherAvoidsFalsePrefixMatches() {
        assertTrue(TraceboardServiceTracingAutoConfiguration.matchesPackage(
                "com.example.shop.OrderService", List.of("com.example.shop")));
        assertFalse(TraceboardServiceTracingAutoConfiguration.matchesPackage(
                "com.example.shopping.CartService", List.of("com.example.shop")));
        assertFalse(TraceboardServiceTracingAutoConfiguration.matchesPackage(
                "io.github.iamkhs.traceboard.service.TraceboardSummaryService", List.of()));
    }

    @Test
    void masksStringLiteralsAndNormalizesWhitespaceInSql() {
        String masked = RequestTraceContext.normalizeAndMaskSql(
                "SELECT  *  FROM  users\nWHERE email = 'alice@example.com' AND note = 'it''s secret'");
        assertEquals("SELECT * FROM users WHERE email = '?' AND note = '?'", masked);
    }

    @Test
    void clearsThreadLocalCleanly() {
        RequestTraceContext ctx = RequestTraceContext.start();
        ctx.recordSql("select 1", 1_000_000L);
        assertFalse(ctx.isNPlusOneSuspected());
        RequestTraceContext.clear();
        assertNull(RequestTraceContext.current());
    }
}

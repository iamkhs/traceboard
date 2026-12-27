package io.github.iamkhs.traceboard.tracing;

import io.github.iamkhs.traceboard.json.SimpleJson;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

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
    void clearsThreadLocalCleanly() {
        RequestTraceContext ctx = RequestTraceContext.start();
        ctx.recordSql("select 1", 1_000_000L);
        assertFalse(ctx.isNPlusOneSuspected());
        RequestTraceContext.clear();
        assertNull(RequestTraceContext.current());
    }
}

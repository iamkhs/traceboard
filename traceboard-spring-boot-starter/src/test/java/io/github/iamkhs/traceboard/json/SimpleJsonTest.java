package io.github.iamkhs.traceboard.json;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SimpleJsonTest {

    @Test
    @SuppressWarnings("unchecked")
    void parsesNestedObjectsArraysEscapesAndPrimitives() {
        String raw = "{\"timestamp\":\"2026-12-27T10:00:00Z\",\"level\":\"INFO\",\"ok\":true,\"err\":null,\"ratio\":1.5,"
                + "\"msg\":\"line1\\n\\\"quoted\\\" \\u0041\","
                + "\"trace\":{\"sqlCount\":19,\"nPlusOneSuspected\":true,\"topQueries\":[{\"count\":9,\"sql\":\"select 1\"}]}}";

        Map<String, Object> parsed = SimpleJson.parseObject(raw);
        assertEquals("INFO", parsed.get("level"));
        assertEquals(Boolean.TRUE, parsed.get("ok"));
        assertNull(parsed.get("err"));
        assertEquals(1.5, parsed.get("ratio"));
        assertEquals("line1\n\"quoted\" A", parsed.get("msg"));

        Map<String, Object> trace = (Map<String, Object>) parsed.get("trace");
        assertEquals(19L, trace.get("sqlCount"));
        assertTrue(Boolean.TRUE.equals(trace.get("nPlusOneSuspected")));
        List<Map<String, Object>> queries = (List<Map<String, Object>>) trace.get("topQueries");
        assertEquals(1, queries.size());
        assertEquals(9L, queries.get(0).get("count"));
    }

    @Test
    void returnsNullForInvalidJson() {
        assertNull(SimpleJson.parseObject(""));
        assertNull(SimpleJson.parseObject("not json"));
        assertNull(SimpleJson.parseObject("{\"unterminated\":"));
        assertNull(SimpleJson.parseObject("[]"));
    }
}

package io.github.iamkhs.traceboard.tracing;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class TraceboardTaskDecoratorTest {

    @AfterEach
    void tearDown() {
        RequestTraceContext.clear();
        MDC.clear();
    }

    @Test
    void propagatesTraceContextAndMdcAcrossAsyncWorkerThreadsAndCleansUp() throws Exception {
        RequestTraceContext ctx = RequestTraceContext.start();
        MDC.put("requestId", "req-async-123");
        MDC.put("tenant", "acme");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            TraceboardTaskDecorator decorator = new TraceboardTaskDecorator();

            CompletableFuture<Void> f1 = CompletableFuture.runAsync(decorator.decorate(() -> {
                assertEquals("req-async-123", MDC.get("requestId"));
                assertEquals("acme", MDC.get("tenant"));
                RequestTraceContext.current().recordSql("select * from orders", 15_000_000L);
                RequestTraceContext.current().recordSpan("AsyncOrderService.load", 20_000_000L);
            }), pool);

            CompletableFuture<String> f2 = CompletableFuture.supplyAsync(TraceboardTaskDecorator.wrap(() -> {
                RequestTraceContext.current().recordSql("select * from items", 10_000_000L);
                return MDC.get("requestId");
            }), pool);

            CompletableFuture.allOf(f1, f2).join();
            assertEquals("req-async-123", f2.get());
            assertEquals(2, ctx.getSqlCount());
            assertEquals(25L, ctx.getDbTimeMs());

            // Verify worker threads have no leaked ThreadLocal / MDC state
            CompletableFuture<Void> cleanCheck = CompletableFuture.runAsync(() -> {
                assertNull(RequestTraceContext.current());
                assertNull(MDC.get("requestId"));
            }, pool);
            cleanCheck.join();
        } finally {
            pool.shutdownNow();
        }
    }
}

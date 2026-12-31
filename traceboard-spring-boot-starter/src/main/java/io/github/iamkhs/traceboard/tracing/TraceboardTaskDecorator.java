package io.github.iamkhs.traceboard.tracing;

import org.slf4j.MDC;
import org.springframework.core.task.TaskDecorator;

import java.util.Map;
import java.util.function.Supplier;

/**
 * Propagates Traceboard's {@link RequestTraceContext} and SLF4J {@link MDC} across
 * {@code @Async} executors and {@code CompletableFuture} tasks without leaking thread-local state.
 * <p>
 * Wire into a {@code ThreadPoolTaskExecutor} via {@code executor.setTaskDecorator(traceboardTaskDecorator)},
 * or wrap ad-hoc tasks with {@link #wrap(Runnable)} / {@link #wrap(Supplier)}.
 */
public class TraceboardTaskDecorator implements TaskDecorator {

    @Override
    public Runnable decorate(Runnable runnable) {
        return wrap(runnable);
    }

    public static Runnable wrap(Runnable runnable) {
        if (runnable == null) {
            return () -> {
            };
        }
        RequestTraceContext parentTrace = RequestTraceContext.current();
        Map<String, String> parentMdc = MDC.getCopyOfContextMap();
        return () -> {
            RequestTraceContext previousTrace = RequestTraceContext.attach(parentTrace);
            Map<String, String> previousMdc = MDC.getCopyOfContextMap();
            setMdc(parentMdc);
            try {
                runnable.run();
            } finally {
                RequestTraceContext.attach(previousTrace);
                setMdc(previousMdc);
            }
        };
    }

    public static <T> Supplier<T> wrap(Supplier<T> supplier) {
        if (supplier == null) {
            return () -> null;
        }
        RequestTraceContext parentTrace = RequestTraceContext.current();
        Map<String, String> parentMdc = MDC.getCopyOfContextMap();
        return () -> {
            RequestTraceContext previousTrace = RequestTraceContext.attach(parentTrace);
            Map<String, String> previousMdc = MDC.getCopyOfContextMap();
            setMdc(parentMdc);
            try {
                return supplier.get();
            } finally {
                RequestTraceContext.attach(previousTrace);
                setMdc(previousMdc);
            }
        };
    }

    private static void setMdc(Map<String, String> contextMap) {
        if (contextMap == null || contextMap.isEmpty()) {
            MDC.clear();
        } else {
            MDC.setContextMap(contextMap);
        }
    }
}

package io.github.iamkhs.traceboard.logging;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.LayoutBase;
import io.github.iamkhs.traceboard.json.SimpleJson;
import io.github.iamkhs.traceboard.tracing.RequestTraceContext;

import java.time.Instant;
import java.util.Map;

/**
 * Zero-dependency Logback layout emitting single-line JSON events for Traceboard.
 */
public class JsonLogLayout extends LayoutBase<ILoggingEvent> {

    @Override
    public String doLayout(ILoggingEvent event) {
        Map<String, String> mdc = event.getMDCPropertyMap();
        String requestId = valueOrDefault(mdc, "requestId", "system");
        String clientIp = valueOrDefault(mdc, "clientIp", "-");
        String tenant = valueOrDefault(mdc, "tenant", "default");
        String user = valueOrDefault(mdc, "user", "anonymous");

        StringBuilder sb = new StringBuilder(256);
        sb.append('{');
        appendField(sb, "timestamp", Instant.ofEpochMilli(event.getTimeStamp()).toString(), false);
        appendField(sb, "level", event.getLevel() != null ? event.getLevel().toString() : "INFO", true);
        appendField(sb, "requestId", requestId, true);
        appendField(sb, "clientIp", clientIp, true);
        appendField(sb, "tenant", tenant, true);
        appendField(sb, "user", user, true);
        appendField(sb, "logger", event.getLoggerName(), true);
        appendField(sb, "thread", event.getThreadName(), true);
        appendField(sb, "message", event.getFormattedMessage(), true);

        IThrowableProxy throwable = event.getThrowableProxy();
        if (throwable != null) {
            appendField(sb, "exception", ThrowableProxyUtil.asString(throwable), true);
        }

        if (mdc != null) {
            String traceJson = mdc.get(RequestTraceContext.MDC_TRACE);
            if (traceJson != null && traceJson.startsWith("{") && traceJson.endsWith("}")) {
                sb.append(",\"trace\":").append(traceJson);
            }
        }

        sb.append("}\n");
        return sb.toString();
    }

    private static String valueOrDefault(Map<String, String> mdc, String key, String fallback) {
        if (mdc == null) {
            return fallback;
        }
        String value = mdc.get(key);
        return (value != null && !value.isBlank()) ? value : fallback;
    }

    private static void appendField(StringBuilder sb, String key, String value, boolean comma) {
        if (comma) {
            sb.append(',');
        }
        sb.append('"');
        SimpleJson.appendEscaped(sb, key);
        sb.append("\":\"");
        SimpleJson.appendEscaped(sb, value != null ? value : "");
        sb.append('"');
    }
}

package io.github.iamkhs.traceboard.logging;

import io.github.iamkhs.traceboard.json.SimpleJson;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses Traceboard JSON and plain-text log lines, extracts timestamps,
 * enriches HTTP access log entries, and evaluates full-text search matches.
 */
public class LogEntryParser {

    private static final Pattern PLAIN_LOG_PATTERN = Pattern.compile(
            "^(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3})\\s+(\\w+)\\s+\\[([^\\]]*)\\]\\s+\\[([^\\]]*)\\]\\s+\\[([^:\\]]*):([^\\]]*)\\]\\s+(\\S+)\\s+-\\s+(.*)$");
    private static final Pattern PLAIN_LOG_LEGACY_PATTERN = Pattern.compile(
            "^(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3})\\s+(\\w+)\\s+\\[([^\\]]*)\\]\\s+\\[([^:\\]]*):([^\\]]*)\\]\\s+(\\S+)\\s+-\\s+(.*)$");
    private static final Pattern HTTP_ACCESS_PATTERN = Pattern.compile(
            "^HTTP\\s+(GET|POST|PUT|PATCH|DELETE|OPTIONS|HEAD)\\s+(\\S+)\\s+->\\s+(\\d{3})\\s+\\((\\d+)\\s+ms\\)$");
    private static final DateTimeFormatter PLAIN_TS_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

    private final LogTailReader tailReader;

    public LogEntryParser(LogTailReader tailReader) {
        this.tailReader = tailReader;
    }

    public LoadedEntries loadRecentEntries(Path baseLogDir, int maxRead) {
        Path jsonFile = baseLogDir.resolve("app-json.log");
        if (Files.exists(jsonFile) && Files.isRegularFile(jsonFile)) {
            return new LoadedEntries("app-json.log", parseJsonLog(jsonFile, maxRead));
        }
        Path plainFile = baseLogDir.resolve("app.log");
        if (Files.exists(plainFile) && Files.isRegularFile(plainFile)) {
            return new LoadedEntries("app.log", parsePlainLog(plainFile, maxRead));
        }
        return new LoadedEntries("none", List.of());
    }

    public List<Map<String, Object>> parseJsonLog(Path file, int maxRead) {
        List<String> lines = tailReader.readTailLines(file, maxRead);
        List<Map<String, Object>> parsed = new ArrayList<>(lines.size());
        for (String line : lines) {
            Map<String, Object> entry = parseJsonLine(line);
            parsed.add(entry != null ? entry : fallbackRawEntry(line));
        }
        return parsed;
    }

    public List<Map<String, Object>> parsePlainLog(Path file, int maxRead) {
        List<String> lines = tailReader.readTailLines(file, maxRead);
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

    public Map<String, Object> parseArchiveLine(String line) {
        String trimmed = line.trim();
        if (trimmed.startsWith("{")) {
            Map<String, Object> json = parseJsonLine(trimmed);
            if (json != null) {
                return json;
            }
        }
        return parsePlainLine(line);
    }

    public Map<String, Object> parseJsonLine(String line) {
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

    public Map<String, Object> parsePlainLine(String line) {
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

    public Map<String, Object> fallbackRawEntry(String line) {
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

    public Map<String, Object> enrichEntry(Map<String, Object> entry) {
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

    public boolean isQuietSelfEntry(Map<String, Object> entry, String basePath) {
        if (entry.get("httpStatus") instanceof Integer status && status >= 400) {
            return false;
        }
        String level = String.valueOf(entry.getOrDefault("level", "INFO")).toUpperCase(Locale.ENGLISH);
        if ("ERROR".equals(level) || "WARN".equals(level)) {
            return false;
        }
        if (entry.get("httpUri") instanceof String uri) {
            if (uri.equals(basePath) || uri.startsWith(basePath + "/") || uri.contains(basePath + "/api/")) {
                return true;
            }
        }
        String msg = String.valueOf(entry.getOrDefault("message", ""));
        return msg.contains(basePath + "/api/");
    }

    public String extractTimestampFast(String line) {
        if (line == null || line.isEmpty()) {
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

    public Instant parseOptionalInstant(String raw) {
        return (raw == null || raw.isBlank()) ? null : parseTimestampInstant(raw.trim());
    }

    public Instant parseTimestampInstant(String raw) {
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

    public boolean containsIgnoreCase(Object value, String needleLower) {
        return value != null && String.valueOf(value).toLowerCase(Locale.ENGLISH).contains(needleLower);
    }

    public boolean matchesSearch(Map<String, Object> entry, String needleLower) {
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

    private static String strOrDefault(Map<String, Object> map, String key, String fallback) {
        Object v = map.get(key);
        return v == null ? fallback : String.valueOf(v);
    }

    public record LoadedEntries(String source, List<Map<String, Object>> entries) {
    }
}

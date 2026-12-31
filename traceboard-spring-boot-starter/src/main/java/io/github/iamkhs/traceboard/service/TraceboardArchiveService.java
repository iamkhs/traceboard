package io.github.iamkhs.traceboard.service;

import io.github.iamkhs.traceboard.TraceboardProperties;
import io.github.iamkhs.traceboard.logging.LogEntryParser;
import io.github.iamkhs.traceboard.logging.LogTailReader;
import io.github.iamkhs.traceboard.web.TraceboardApiException;
import org.springframework.http.HttpStatus;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Handles archive discovery, path validation, bounded gzip preview, range source resolution,
 * and log file downloads.
 */
public class TraceboardArchiveService {

    private static final int MIN_LINES = 1;
    private static final int MAX_PREVIEW_LINES = 500;
    private static final int MAX_ARCHIVE_SCAN_LINES = 50_000;

    private static final Pattern ARCHIVE_NAME_PATTERN = Pattern.compile("^[A-Za-z0-9._-]+\\.gz$");
    private static final Pattern DATED_ARCHIVE_PATTERN = Pattern.compile("^(app-json|app)-(\\d{4}-\\d{2}-\\d{2})\\.(\\d+)\\.log\\.gz$");

    private final TraceboardProperties properties;
    private final LogTailReader tailReader;
    private final LogEntryParser entryParser;

    public TraceboardArchiveService(
            TraceboardProperties properties,
            LogTailReader tailReader,
            LogEntryParser entryParser
    ) {
        this.properties = properties;
        this.tailReader = tailReader;
        this.entryParser = entryParser;
    }

    public Path baseLogDir() {
        return Path.of(properties.getLogDir()).toAbsolutePath().normalize();
    }

    public List<Map<String, Object>> listArchives() {
        return listArchivePaths().stream()
                .map(this::describeFile)
                .toList();
    }

    public List<Path> listArchivePaths() {
        Path archiveDir = baseLogDir().resolve("archive");
        if (!Files.isDirectory(archiveDir)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(archiveDir)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".gz"))
                    .sorted(Comparator.comparingLong(this::lastModifiedSafe).reversed())
                    .toList();
        } catch (IOException ex) {
            return List.of();
        }
    }

    public Map<String, Object> describeFile(Path file) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("name", file.getFileName().toString());
        boolean exists = Files.exists(file) && Files.isRegularFile(file);
        info.put("exists", exists);
        if (exists) {
            try {
                info.put("sizeBytes", Files.size(file));
                info.put("lastModified", Files.getLastModifiedTime(file).toInstant().toString());
            } catch (IOException ex) {
                info.put("sizeBytes", 0L);
                info.put("lastModified", null);
            }
        } else {
            info.put("sizeBytes", 0L);
            info.put("lastModified", null);
        }
        return info;
    }

    public Map<String, Object> previewArchive(String fileName, String level, String search, Integer lines) {
        Path target = resolveValidatedArchive(fileName);
        int limit = clampLines(lines, MAX_PREVIEW_LINES);
        Set<String> levelFilters = normalizeLevels(level);
        String searchFilter = (search != null && !search.isBlank()) ? search.trim().toLowerCase(Locale.ENGLISH) : null;

        Deque<Map<String, Object>> ring = new ArrayDeque<>(limit);
        int totalMatched = 0;
        int scanned = 0;
        boolean truncated = false;
        Map<String, Object> lastPlainEntry = null;

        try (BufferedReader reader = tailReader.openLogReader(target, true)) {
            String line;
            while ((line = reader.readLine()) != null) {
                scanned++;
                if (scanned > MAX_ARCHIVE_SCAN_LINES) {
                    truncated = true;
                    break;
                }
                if (line.isBlank()) {
                    continue;
                }
                Map<String, Object> entry = entryParser.parseArchiveLine(line);
                if (entry == null && lastPlainEntry != null) {
                    String existing = lastPlainEntry.get("exception") instanceof String s ? s + "\n" : "";
                    lastPlainEntry.put("exception", existing + line);
                    lastPlainEntry.put("hasException", true);
                    continue;
                }
                if (entry == null) {
                    entry = entryParser.fallbackRawEntry(line);
                }
                lastPlainEntry = entry;
                if (!levelFilters.isEmpty()) {
                    String entryLvl = String.valueOf(entry.getOrDefault("level", "INFO")).toUpperCase(Locale.ENGLISH);
                    if (!levelFilters.contains(entryLvl)) {
                        continue;
                    }
                }
                if (searchFilter != null && !entryParser.matchesSearch(entry, searchFilter)) {
                    continue;
                }
                totalMatched++;
                if (ring.size() >= limit) {
                    ring.pollFirst();
                }
                ring.addLast(entry);
            }
        } catch (IOException ex) {
            throw new TraceboardApiException(HttpStatus.BAD_REQUEST, "Unable to read gzip archive: " + fileName);
        }

        List<Map<String, Object>> entries = new ArrayList<>(ring);
        Collections.reverse(entries);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("fileName", fileName);
        payload.put("scannedLines", Math.min(scanned, MAX_ARCHIVE_SCAN_LINES));
        payload.put("truncated", truncated);
        payload.put("totalMatched", totalMatched);
        payload.put("returned", entries.size());
        payload.put("entries", entries);
        return payload;
    }

    public byte[] readArchiveBytes(String fileName) {
        Path target = resolveValidatedArchive(fileName);
        try {
            return Files.readAllBytes(target);
        } catch (IOException ex) {
            throw new TraceboardApiException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to read archive: " + fileName);
        }
    }

    public Path resolveActiveLogPath(String type) {
        String normalized = type == null ? "app" : type.trim().toLowerCase(Locale.ENGLISH);
        String fileName = switch (normalized) {
            case "app" -> "app.log";
            case "error" -> "error.log";
            case "json" -> "app-json.log";
            default -> throw new TraceboardApiException(HttpStatus.BAD_REQUEST,
                    "Invalid log type. Supported values: app, error, json");
        };
        Path file = baseLogDir().resolve(fileName).normalize();
        if (!file.startsWith(baseLogDir()) || !Files.exists(file) || !Files.isRegularFile(file)) {
            throw new TraceboardApiException(HttpStatus.NOT_FOUND, "Log file not found: " + fileName);
        }
        return file;
    }

    public DownloadableLog readActiveLog(String type) {
        Path file = resolveActiveLogPath(type);
        try {
            return new DownloadableLog(file.getFileName().toString(), Files.readAllBytes(file));
        } catch (IOException ex) {
            throw new TraceboardApiException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "Failed to read log file: " + file.getFileName());
        }
    }

    public List<Path> resolveRangeSources(Instant fromInstant, Instant toInstant) {
        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        LocalDate minDate = fromInstant != null ? minDateAcrossZones(fromInstant) : today.minusDays(30);
        LocalDate maxDate = toInstant != null ? maxDateAcrossZones(toInstant) : today.plusDays(1);

        Map<LocalDate, List<DatedArchive>> jsonByDate = new TreeMap<>();
        Map<LocalDate, List<DatedArchive>> plainByDate = new TreeMap<>();

        Path archiveDir = baseLogDir().resolve("archive");
        if (Files.isDirectory(archiveDir)) {
            try (Stream<Path> stream = Files.list(archiveDir)) {
                stream.filter(Files::isRegularFile).forEach(p -> {
                    Matcher m = DATED_ARCHIVE_PATTERN.matcher(p.getFileName().toString());
                    if (!m.matches()) {
                        return;
                    }
                    LocalDate fileDate;
                    try {
                        fileDate = LocalDate.parse(m.group(2));
                    } catch (Exception ignored) {
                        return;
                    }
                    if (fileDate.isBefore(minDate) || fileDate.isAfter(maxDate)) {
                        return;
                    }
                    String prefix = m.group(1);
                    DatedArchive entry = new DatedArchive(fileDate, Integer.parseInt(m.group(3)), p);
                    if ("app-json".equals(prefix)) {
                        jsonByDate.computeIfAbsent(fileDate, k -> new ArrayList<>()).add(entry);
                    } else {
                        plainByDate.computeIfAbsent(fileDate, k -> new ArrayList<>()).add(entry);
                    }
                });
            } catch (IOException ignored) {
            }
        }

        Set<LocalDate> matchedDates = new TreeSet<>();
        matchedDates.addAll(jsonByDate.keySet());
        matchedDates.addAll(plainByDate.keySet());

        List<Path> sources = new ArrayList<>();
        for (LocalDate d : matchedDates) {
            List<DatedArchive> chosen = jsonByDate.containsKey(d) ? jsonByDate.get(d) : plainByDate.get(d);
            chosen.sort(Comparator.comparingInt(DatedArchive::rollIndex));
            for (DatedArchive da : chosen) {
                sources.add(da.path());
            }
        }

        boolean includeActive = toInstant == null || !maxDate.isBefore(today) || sources.isEmpty();
        if (includeActive) {
            Path base = baseLogDir();
            Path jsonFile = base.resolve("app-json.log");
            Path plainFile = base.resolve("app.log");
            if (Files.exists(jsonFile) && Files.isRegularFile(jsonFile)) {
                sources.add(jsonFile);
            } else if (Files.exists(plainFile) && Files.isRegularFile(plainFile)) {
                sources.add(plainFile);
            }
        }
        return sources;
    }

    public Path resolveValidatedArchive(String fileName) {
        if (fileName == null || !ARCHIVE_NAME_PATTERN.matcher(fileName).matches() || fileName.contains("..")) {
            throw new TraceboardApiException(HttpStatus.BAD_REQUEST, "Invalid archive filename");
        }
        Path archiveDir = baseLogDir().resolve("archive").normalize();
        Path target = archiveDir.resolve(fileName).normalize();
        if (!target.startsWith(archiveDir)) {
            throw new TraceboardApiException(HttpStatus.BAD_REQUEST, "Invalid archive path");
        }
        if (!Files.exists(target) || !Files.isRegularFile(target)) {
            throw new TraceboardApiException(HttpStatus.NOT_FOUND, "Archive file not found: " + fileName);
        }
        return target;
    }

    private long lastModifiedSafe(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException ex) {
            return 0L;
        }
    }

    private static LocalDate minDateAcrossZones(Instant instant) {
        LocalDate utc = instant.atZone(ZoneOffset.UTC).toLocalDate();
        LocalDate local = instant.atZone(ZoneId.systemDefault()).toLocalDate();
        return utc.isBefore(local) ? utc : local;
    }

    private static LocalDate maxDateAcrossZones(Instant instant) {
        LocalDate utc = instant.atZone(ZoneOffset.UTC).toLocalDate();
        LocalDate local = instant.atZone(ZoneId.systemDefault()).toLocalDate();
        return utc.isAfter(local) ? utc : local;
    }

    private static int clampLines(Integer lines, int max) {
        if (lines == null) {
            return Math.min(200, max);
        }
        return Math.max(MIN_LINES, Math.min(max, lines));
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

    public record DownloadableLog(String fileName, byte[] content) {
    }

    private record DatedArchive(LocalDate date, int rollIndex, Path path) {
    }
}

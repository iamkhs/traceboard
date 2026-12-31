package io.github.iamkhs.traceboard.service;

import io.github.iamkhs.traceboard.TraceboardProperties;
import io.github.iamkhs.traceboard.metrics.TraceboardRequestMetrics;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;

import javax.sql.DataSource;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryUsage;
import java.lang.management.ThreadMXBean;
import java.lang.reflect.Method;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Collects JVM, disk, HikariCP pool, application health, and in-memory HTTP percentile metrics.
 * Avoids re-reading/parsing log files on every {@code /api/summary} poll so dashboard polling
 * adds negligible CPU and disk I/O overhead.
 */
public class TraceboardSummaryService {

    private final TraceboardProperties properties;
    private final Environment environment;
    private final ObjectProvider<DataSource> dataSourceProvider;
    private final TraceboardArchiveService archiveService;
    private final TraceboardHealthService healthService;
    private final TraceboardRequestMetrics requestMetrics;

    public TraceboardSummaryService(
            TraceboardProperties properties,
            Environment environment,
            ObjectProvider<DataSource> dataSourceProvider,
            TraceboardArchiveService archiveService,
            TraceboardHealthService healthService,
            TraceboardRequestMetrics requestMetrics
    ) {
        this.properties = properties;
        this.environment = environment;
        this.dataSourceProvider = dataSourceProvider;
        this.archiveService = archiveService;
        this.healthService = healthService;
        this.requestMetrics = requestMetrics;
    }

    public Map<String, Object> getSummary() {
        MemoryMXBean memoryMXBean = ManagementFactory.getMemoryMXBean();
        MemoryUsage heap = memoryMXBean.getHeapMemoryUsage();
        long heapUsed = heap.getUsed();
        long heapMax = heap.getMax() > 0 ? heap.getMax() : heap.getCommitted();
        double heapPercent = heapMax > 0 ? roundOneDecimal((heapUsed * 100.0) / heapMax) : 0.0;

        MemoryUsage nonHeap = memoryMXBean.getNonHeapMemoryUsage();
        long nonHeapUsed = Math.max(0L, nonHeap.getUsed());

        ThreadMXBean threadMXBean = ManagementFactory.getThreadMXBean();
        Map<String, Object> threads = new LinkedHashMap<>();
        threads.put("live", threadMXBean.getThreadCount());
        threads.put("peak", threadMXBean.getPeakThreadCount());
        threads.put("daemon", threadMXBean.getDaemonThreadCount());

        Map<String, Object> dbPool = readDbPoolStats(dataSourceProvider != null ? dataSourceProvider.getIfAvailable() : null);

        Path base = archiveService.baseLogDir();
        Path jsonFile = base.resolve("app-json.log");
        Path appFile = base.resolve("app.log");
        Path errFile = base.resolve("error.log");
        List<Map<String, Object>> logFiles = List.of(
                archiveService.describeFile(appFile),
                archiveService.describeFile(errFile),
                archiveService.describeFile(jsonFile)
        );
        String logSource = Files.isRegularFile(jsonFile)
                ? "app-json.log"
                : (Files.isRegularFile(appFile) ? "app.log" : "none");

        Map<String, Object> disk = describeDiskUsage(base);
        int archiveCount = archiveService.listArchivePaths().size();

        TraceboardHealthService.HealthReport health = healthService.evaluate(heapPercent, disk, dbPool);
        Map<String, Object> httpStats = requestMetrics.snapshot(properties.getSlowThresholdMs());

        Map<String, Object> retentionPolicy = new LinkedHashMap<>();
        retentionPolicy.put("maxFileSize", "50MB");
        retentionPolicy.put("maxHistoryDays", 30);
        retentionPolicy.put("totalSizeCap", "2GB");
        retentionPolicy.put("archiveFormat", "gzip (.gz)");

        String[] profiles = environment.getActiveProfiles().length > 0
                ? environment.getActiveProfiles()
                : environment.getDefaultProfiles();

        String appName = properties.getAppName();
        if (appName == null || appName.isBlank()) {
            appName = environment.getProperty("spring.application.name", "Spring Boot App");
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("appName", appName);
        payload.put("status", health.status());
        payload.put("healthSource", health.source());
        payload.put("healthChecks", health.checks());
        payload.put("uptimeSeconds", ManagementFactory.getRuntimeMXBean().getUptime() / 1000L);
        payload.put("javaVersion", System.getProperty("java.version"));
        payload.put("cpuCores", Runtime.getRuntime().availableProcessors());
        payload.put("activeProfiles", List.of(profiles));
        payload.put("heapUsedBytes", heapUsed);
        payload.put("heapMaxBytes", heapMax);
        payload.put("heapUsedPercent", heapPercent);
        payload.put("nonHeapUsedBytes", nonHeapUsed);
        payload.put("threads", threads);
        payload.put("dbPool", dbPool);
        payload.put("disk", disk);
        payload.put("retentionPolicy", retentionPolicy);
        payload.put("logFiles", logFiles);
        payload.put("archiveCount", archiveCount);
        payload.put("logSource", logSource);
        payload.put("httpStats", httpStats);
        return payload;
    }

    private Map<String, Object> readDbPoolStats(DataSource ds) {
        Map<String, Object> dbPool = new LinkedHashMap<>();
        dbPool.put("active", 0);
        dbPool.put("idle", 0);
        dbPool.put("total", 0);
        dbPool.put("max", 0);
        dbPool.put("pending", 0);
        if (ds == null) {
            return dbPool;
        }
        Object current = ds;
        int depth = 0;
        while (current != null && depth < 5) {
            if (isHikariDataSource(current)) {
                try {
                    Method getPool = current.getClass().getMethod("getHikariPoolMXBean");
                    Method getMax = current.getClass().getMethod("getMaximumPoolSize");
                    Object bean = getPool.invoke(current);
                    if (bean != null) {
                        dbPool.put("active", invokeInt(bean, "getActiveConnections"));
                        dbPool.put("idle", invokeInt(bean, "getIdleConnections"));
                        dbPool.put("total", invokeInt(bean, "getTotalConnections"));
                        dbPool.put("pending", invokeInt(bean, "getThreadsAwaitingConnection"));
                        dbPool.put("max", getMax.invoke(current));
                    }
                } catch (ReflectiveOperationException ignored) {
                }
                return dbPool;
            }
            Object unwrapped = unwrapTargetDataSource(current);
            if (unwrapped != null && unwrapped != current) {
                current = unwrapped;
                depth++;
                continue;
            }
            break;
        }
        return dbPool;
    }

    private static boolean isHikariDataSource(Object candidate) {
        Class<?> cls = candidate.getClass();
        while (cls != null && cls != Object.class) {
            if ("com.zaxxer.hikari.HikariDataSource".equals(cls.getName())) {
                return true;
            }
            cls = cls.getSuperclass();
        }
        return false;
    }

    private static Object unwrapTargetDataSource(Object candidate) {
        try {
            Method m = candidate.getClass().getMethod("getTargetDataSource");
            return m.invoke(candidate);
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    private static int invokeInt(Object target, String methodName) throws ReflectiveOperationException {
        Object val = target.getClass().getMethod(methodName).invoke(target);
        return val instanceof Number n ? n.intValue() : 0;
    }

    private Map<String, Object> describeDiskUsage(Path dir) {
        Map<String, Object> disk = new LinkedHashMap<>();
        try {
            Path probe = Files.exists(dir) ? dir : dir.getParent();
            if (probe == null || !Files.exists(probe)) {
                probe = Path.of(".").toAbsolutePath().normalize();
            }
            FileStore store = Files.getFileStore(probe);
            long total = store.getTotalSpace();
            long free = store.getUsableSpace();
            long used = Math.max(0L, total - free);
            double usedPercent = total > 0 ? roundOneDecimal((used * 100.0) / total) : 0.0;
            disk.put("totalBytes", total);
            disk.put("freeBytes", free);
            disk.put("usedPercent", usedPercent);
        } catch (IOException ex) {
            disk.put("totalBytes", 0L);
            disk.put("freeBytes", 0L);
            disk.put("usedPercent", 0.0);
        }
        return disk;
    }

    private static double roundOneDecimal(double val) {
        return Math.round(val * 10.0) / 10.0;
    }
}

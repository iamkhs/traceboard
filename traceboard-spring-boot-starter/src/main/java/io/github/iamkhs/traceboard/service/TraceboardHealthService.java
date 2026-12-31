package io.github.iamkhs.traceboard.service;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationContext;

import javax.sql.DataSource;
import java.lang.reflect.Method;
import java.sql.Connection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Production-grade application health evaluator with zero hard dependency on Spring Boot Actuator.
 * <p>
 * When Spring Boot Actuator's {@code HealthEndpoint} is available, delegates to it and exposes its
 * aggregated status and components. Otherwise, runs lightweight built-in checks (cached JDBC
 * {@code Connection.isValid(2)} probe, HikariCP pending-thread pressure, disk space, and JVM heap).
 */
public class TraceboardHealthService {

    private static final long DB_PROBE_CACHE_MS = 10_000L;
    private static final int DB_VALID_TIMEOUT_SEC = 2;
    private static final long MIN_FREE_DISK_BYTES = 50L * 1024L * 1024L;
    private static final double DISK_DOWN_PERCENT = 98.0;
    private static final double DISK_DEGRADED_PERCENT = 90.0;
    private static final double HEAP_DEGRADED_PERCENT = 95.0;

    private final ApplicationContext applicationContext;
    private final ObjectProvider<DataSource> dataSourceProvider;

    private volatile long lastDbProbeMs = 0L;
    private volatile boolean lastDbProbeHealthy = true;

    public TraceboardHealthService(
            ApplicationContext applicationContext,
            ObjectProvider<DataSource> dataSourceProvider
    ) {
        this.applicationContext = applicationContext;
        this.dataSourceProvider = dataSourceProvider;
    }

    public HealthReport evaluate(
            double heapUsedPercent,
            Map<String, Object> disk,
            Map<String, Object> dbPool
    ) {
        HealthReport actuatorReport = tryActuatorHealth();
        if (actuatorReport != null) {
            return actuatorReport;
        }
        return evaluateBuiltIn(heapUsedPercent, disk, dbPool);
    }

    private HealthReport tryActuatorHealth() {
        if (applicationContext == null) {
            return null;
        }
        try {
            Class<?> endpointClass = Class.forName("org.springframework.boot.actuate.health.HealthEndpoint");
            Object endpoint = applicationContext.getBeanProvider(endpointClass).getIfAvailable();
            if (endpoint == null) {
                return null;
            }
            Object healthComponent = endpointClass.getMethod("health").invoke(endpoint);
            if (healthComponent == null) {
                return null;
            }
            String status = extractActuatorStatusCode(healthComponent);
            Map<String, String> checks = new LinkedHashMap<>();
            try {
                Method getComponents = healthComponent.getClass().getMethod("getComponents");
                Object compsObj = getComponents.invoke(healthComponent);
                if (compsObj instanceof Map<?, ?> compMap) {
                    for (Map.Entry<?, ?> entry : compMap.entrySet()) {
                        if (entry.getKey() != null && entry.getValue() != null) {
                            checks.put(String.valueOf(entry.getKey()), extractActuatorStatusCode(entry.getValue()));
                        }
                    }
                }
            } catch (ReflectiveOperationException ignored) {
            }
            return new HealthReport(status, "actuator", checks);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String extractActuatorStatusCode(Object healthComponent) {
        try {
            Object statusObj = healthComponent.getClass().getMethod("getStatus").invoke(healthComponent);
            if (statusObj != null) {
                Object code = statusObj.getClass().getMethod("getCode").invoke(statusObj);
                if (code != null && !String.valueOf(code).isBlank()) {
                    return String.valueOf(code).toUpperCase();
                }
            }
        } catch (ReflectiveOperationException ignored) {
        }
        return "UNKNOWN";
    }

    private HealthReport evaluateBuiltIn(
            double heapUsedPercent,
            Map<String, Object> disk,
            Map<String, Object> dbPool
    ) {
        Map<String, String> checks = new LinkedHashMap<>();
        boolean anyDown = false;
        boolean anyDegraded = false;

        // 1. Database connectivity + pool saturation check (if DataSource exists)
        DataSource ds = dataSourceProvider != null ? dataSourceProvider.getIfAvailable() : null;
        if (ds != null) {
            boolean dbReachable = probeDatabaseCached(ds);
            int pending = dbPool != null && dbPool.get("pending") instanceof Number n ? n.intValue() : 0;
            if (!dbReachable) {
                checks.put("db", "DOWN");
                anyDown = true;
            } else if (pending > 0) {
                checks.put("db", "DEGRADED");
                anyDegraded = true;
            } else {
                checks.put("db", "UP");
            }
        }

        // 2. Disk space check on log directory
        long totalDisk = disk != null && disk.get("totalBytes") instanceof Number n ? n.longValue() : 0L;
        long freeDisk = disk != null && disk.get("freeBytes") instanceof Number n ? n.longValue() : 0L;
        double usedDiskPct = disk != null && disk.get("usedPercent") instanceof Number n ? n.doubleValue() : 0.0;
        if (totalDisk > 0L) {
            if (freeDisk < MIN_FREE_DISK_BYTES || usedDiskPct >= DISK_DOWN_PERCENT) {
                checks.put("disk", "DOWN");
                anyDown = true;
            } else if (usedDiskPct >= DISK_DEGRADED_PERCENT) {
                checks.put("disk", "DEGRADED");
                anyDegraded = true;
            } else {
                checks.put("disk", "UP");
            }
        }

        // 3. JVM heap pressure check
        if (heapUsedPercent >= HEAP_DEGRADED_PERCENT) {
            checks.put("jvm", "DEGRADED");
            anyDegraded = true;
        } else {
            checks.put("jvm", "UP");
        }

        String overall = anyDown ? "DOWN" : (anyDegraded ? "DEGRADED" : "UP");
        return new HealthReport(overall, "builtin", checks);
    }

    private boolean probeDatabaseCached(DataSource ds) {
        long now = System.currentTimeMillis();
        if (now - lastDbProbeMs < DB_PROBE_CACHE_MS) {
            return lastDbProbeHealthy;
        }
        boolean healthy;
        try (Connection conn = ds.getConnection()) {
            healthy = conn != null && conn.isValid(DB_VALID_TIMEOUT_SEC);
        } catch (Throwable ex) {
            healthy = false;
        }
        lastDbProbeHealthy = healthy;
        lastDbProbeMs = now;
        return healthy;
    }

    public record HealthReport(String status, String source, Map<String, String> checks) {
    }
}

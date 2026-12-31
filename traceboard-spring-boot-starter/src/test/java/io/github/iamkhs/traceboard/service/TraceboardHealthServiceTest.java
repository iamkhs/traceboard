package io.github.iamkhs.traceboard.service;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TraceboardHealthServiceTest {

    @Test
    void builtInHealthReportsUpWhenDbDiskAndJvmAreHealthy() {
        DataSource healthyDs = mockDataSource(true, false);
        TraceboardHealthService svc = new TraceboardHealthService(null, providerOf(healthyDs));

        TraceboardHealthService.HealthReport report = svc.evaluate(
                45.0,
                Map.of("totalBytes", 10_000_000_000L, "freeBytes", 5_000_000_000L, "usedPercent", 50.0),
                Map.of("pending", 0)
        );
        assertEquals("UP", report.status());
        assertEquals("builtin", report.source());
        assertEquals("UP", report.checks().get("db"));
        assertEquals("UP", report.checks().get("disk"));
        assertEquals("UP", report.checks().get("jvm"));
    }

    @Test
    void builtInHealthReportsDownWhenDatabaseUnreachable() {
        DataSource brokenDs = mockDataSource(false, true);
        TraceboardHealthService svc = new TraceboardHealthService(null, providerOf(brokenDs));

        TraceboardHealthService.HealthReport report = svc.evaluate(
                30.0,
                Map.of("totalBytes", 10_000_000_000L, "freeBytes", 5_000_000_000L, "usedPercent", 50.0),
                Map.of("pending", 0)
        );
        assertEquals("DOWN", report.status());
        assertEquals("DOWN", report.checks().get("db"));
    }

    @Test
    void builtInHealthReportsDegradedWhenPoolHasPendingThreadsOrHighHeap() {
        DataSource healthyDs = mockDataSource(true, false);
        TraceboardHealthService svc = new TraceboardHealthService(null, providerOf(healthyDs));

        TraceboardHealthService.HealthReport report = svc.evaluate(
                96.0,
                Map.of("totalBytes", 10_000_000_000L, "freeBytes", 5_000_000_000L, "usedPercent", 50.0),
                Map.of("pending", 3)
        );
        assertEquals("DEGRADED", report.status());
        assertEquals("DEGRADED", report.checks().get("db"));
        assertEquals("DEGRADED", report.checks().get("jvm"));
    }

    private static DataSource mockDataSource(boolean valid, boolean throwOnConnect) {
        Connection conn = (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    if ("isValid".equals(method.getName())) return valid;
                    if ("close".equals(method.getName())) return null;
                    return null;
                }
        );
        return (DataSource) Proxy.newProxyInstance(
                DataSource.class.getClassLoader(),
                new Class<?>[]{DataSource.class},
                (proxy, method, args) -> {
                    if ("getConnection".equals(method.getName())) {
                        if (throwOnConnect) throw new SQLException("DB offline");
                        return conn;
                    }
                    return null;
                }
        );
    }

    private static ObjectProvider<DataSource> providerOf(DataSource ds) {
        return new ObjectProvider<>() {
            @Override
            public DataSource getObject(Object... args) {
                return ds;
            }

            @Override
            public DataSource getIfAvailable() {
                return ds;
            }

            @Override
            public DataSource getIfUnique() {
                return ds;
            }

            @Override
            public DataSource getObject() {
                return ds;
            }
        };
    }
}

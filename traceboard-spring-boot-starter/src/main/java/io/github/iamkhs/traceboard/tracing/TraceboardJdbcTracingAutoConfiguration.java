package io.github.iamkhs.traceboard.tracing;

import io.github.iamkhs.traceboard.TraceboardProperties;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Role;
import org.springframework.jdbc.datasource.DelegatingDataSource;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Set;

/**
 * Isolated JDBC SQL tracing auto-configuration.
 * Only loads when both {@link DataSource} and Spring JDBC's {@link DelegatingDataSource} are on the classpath.
 */
@AutoConfiguration
@EnableConfigurationProperties(TraceboardProperties.class)
@ConditionalOnClass({DataSource.class, DelegatingDataSource.class})
@ConditionalOnProperty(prefix = "traceboard", name = "enabled", havingValue = "true", matchIfMissing = true)
public class TraceboardJdbcTracingAutoConfiguration {

    private static final Set<String> EXECUTE_METHODS = Set.of(
            "execute", "executeQuery", "executeUpdate",
            "executeBatch", "executeLargeUpdate", "executeLargeBatch"
    );

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    public static BeanPostProcessor traceboardDataSourcePostProcessor() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
                if (bean instanceof DataSource ds && !(bean instanceof TracingDataSource)) {
                    return new TracingDataSource(ds);
                }
                return bean;
            }
        };
    }

    public static final class TracingDataSource extends DelegatingDataSource {

        public TracingDataSource(DataSource targetDataSource) {
            super(targetDataSource);
        }

        @Override
        public Connection getConnection() throws SQLException {
            Connection conn = super.getConnection();
            RequestTraceContext ctx = RequestTraceContext.current();
            return ctx == null ? conn : wrapConnection(conn, ctx);
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            Connection conn = super.getConnection(username, password);
            RequestTraceContext ctx = RequestTraceContext.current();
            return ctx == null ? conn : wrapConnection(conn, ctx);
        }

        @Override
        public <T> T unwrap(Class<T> iface) throws SQLException {
            if (iface.isInstance(this)) {
                return iface.cast(this);
            }
            DataSource target = getTargetDataSource();
            if (target != null && iface.isInstance(target)) {
                return iface.cast(target);
            }
            return super.unwrap(iface);
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) throws SQLException {
            if (iface.isInstance(this)) {
                return true;
            }
            DataSource target = getTargetDataSource();
            return (target != null && iface.isInstance(target)) || super.isWrapperFor(iface);
        }

        private static Connection wrapConnection(Connection delegate, RequestTraceContext ctx) {
            return (Connection) Proxy.newProxyInstance(
                    Connection.class.getClassLoader(),
                    new Class<?>[]{Connection.class},
                    (proxy, method, args) -> {
                        try {
                            Object result = method.invoke(delegate, args);
                            String name = method.getName();
                            if (result instanceof CallableStatement cs && "prepareCall".equals(name)) {
                                String sql = (args != null && args.length > 0 && args[0] instanceof String s) ? s : null;
                                return wrapStatement(cs, CallableStatement.class, sql, ctx);
                            }
                            if (result instanceof PreparedStatement ps && "prepareStatement".equals(name)) {
                                String sql = (args != null && args.length > 0 && args[0] instanceof String s) ? s : null;
                                return wrapStatement(ps, PreparedStatement.class, sql, ctx);
                            }
                            if (result instanceof Statement st && "createStatement".equals(name)) {
                                return wrapStatement(st, Statement.class, null, ctx);
                            }
                            return result;
                        } catch (InvocationTargetException ex) {
                            throw ex.getTargetException();
                        }
                    }
            );
        }

        private static <T extends Statement> T wrapStatement(
                T delegate,
                Class<T> iface,
                String boundSql,
                RequestTraceContext ctx
        ) {
            return iface.cast(Proxy.newProxyInstance(
                    iface.getClassLoader(),
                    new Class<?>[]{iface},
                    (proxy, method, args) -> {
                        String name = method.getName();
                        boolean timed = EXECUTE_METHODS.contains(name);
                        long start = timed ? System.nanoTime() : 0L;
                        try {
                            return method.invoke(delegate, args);
                        } catch (InvocationTargetException ex) {
                            throw ex.getTargetException();
                        } finally {
                            if (timed) {
                                String sql = (args != null && args.length > 0 && args[0] instanceof String s)
                                        ? s
                                        : boundSql;
                                ctx.recordSql(sql, System.nanoTime() - start);
                            }
                        }
                    }
            ));
        }
    }
}

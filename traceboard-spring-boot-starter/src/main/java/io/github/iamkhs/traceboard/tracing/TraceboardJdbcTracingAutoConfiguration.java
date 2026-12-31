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
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Set;

/**
 * Isolated JDBC SQL tracing auto-configuration.
 * <p>
 * Preserves concrete {@link DataSource} bean types (such as {@code HikariDataSource}) by using a
 * Spring AOP CGLIB proxy when Spring AOP is available, falling back to {@link TracingDataSource}
 * when AOP is absent or the bean class is {@code final}.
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
    @ConditionalOnProperty(prefix = "traceboard.tracing", name = "jdbc-enabled", havingValue = "true", matchIfMissing = true)
    public static BeanPostProcessor traceboardDataSourcePostProcessor() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
                if (bean instanceof DataSource ds && !(bean instanceof TracingDataSource) && !isAlreadyProxiedByTraceboard(bean)) {
                    Object cglibProxy = tryCreateClassPreservingProxy(ds);
                    return cglibProxy != null ? cglibProxy : new TracingDataSource(ds);
                }
                return bean;
            }
        };
    }

    private static boolean isAlreadyProxiedByTraceboard(Object bean) {
        return bean instanceof TraceboardProxiedDataSource;
    }

    /**
     * Reflectively uses Spring AOP's {@code ProxyFactory} (CGLIB subclass proxy) so beans injected
     * by concrete type (e.g., {@code @Autowired HikariDataSource}) continue to resolve cleanly.
     */
    private static Object tryCreateClassPreservingProxy(DataSource target) {
        Class<?> targetClass = target.getClass();
        if (Modifier.isFinal(targetClass.getModifiers()) || Proxy.isProxyClass(targetClass)) {
            return null;
        }
        try {
            Class<?> proxyFactoryClass = Class.forName("org.springframework.aop.framework.ProxyFactory");
            Class<?> methodInterceptorClass = Class.forName("org.aopalliance.intercept.MethodInterceptor");
            Object factory = proxyFactoryClass.getConstructor(Object.class).newInstance(target);
            proxyFactoryClass.getMethod("setProxyTargetClass", boolean.class).invoke(factory, true);
            proxyFactoryClass.getMethod("addInterface", Class.class).invoke(factory, TraceboardProxiedDataSource.class);

            Object interceptor = Proxy.newProxyInstance(
                    methodInterceptorClass.getClassLoader(),
                    new Class<?>[]{methodInterceptorClass},
                    (proxy, method, args) -> {
                        if ("invoke".equals(method.getName()) && args != null && args.length == 1) {
                            Object invocation = args[0];
                            Method targetMethod = (Method) invocation.getClass().getMethod("getMethod").invoke(invocation);
                            Object result = invocation.getClass().getMethod("proceed").invoke(invocation);
                            if ("getConnection".equals(targetMethod.getName()) && result instanceof Connection conn) {
                                RequestTraceContext ctx = RequestTraceContext.current();
                                return ctx == null ? conn : TracingDataSource.wrapConnection(conn, ctx);
                            }
                            return result;
                        }
                        return null;
                    }
            );
            proxyFactoryClass.getMethod("addAdvice", Class.forName("org.aopalliance.aop.Advice"))
                    .invoke(factory, interceptor);
            return proxyFactoryClass.getMethod("getProxy").invoke(factory);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Marker interface added to CGLIB-proxied DataSources to prevent double-wrapping.
     */
    public interface TraceboardProxiedDataSource {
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

        static Connection wrapConnection(Connection delegate, RequestTraceContext ctx) {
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

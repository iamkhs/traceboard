package io.github.iamkhs.traceboard.tracing;

import io.github.iamkhs.traceboard.TraceboardProperties;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.Advisor;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.annotation.AnnotationMatchingPointcut;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurationPackages;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Role;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Isolated {@code @Service} span instrumentation auto-configuration.
 * Only loads when Spring AOP is present on the classpath.
 */
@AutoConfiguration
@EnableConfigurationProperties(TraceboardProperties.class)
@ConditionalOnClass({Advisor.class, MethodInterceptor.class, DefaultPointcutAdvisor.class})
@ConditionalOnProperty(prefix = "traceboard", name = "enabled", havingValue = "true", matchIfMissing = true)
public class TraceboardServiceTracingAutoConfiguration {

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    public static Advisor traceboardServiceSpanAdvisor(
            BeanFactory beanFactory,
            TraceboardProperties properties
    ) {
        List<String> configured = properties.getTracePackages();
        List<String> packages = (configured != null && !configured.isEmpty())
                ? configured
                : (AutoConfigurationPackages.has(beanFactory)
                        ? AutoConfigurationPackages.get(beanFactory)
                        : List.of());

        AnnotationMatchingPointcut pointcut = new AnnotationMatchingPointcut(Service.class, true);
        MethodInterceptor interceptor = invocation -> {
            RequestTraceContext ctx = RequestTraceContext.current();
            if (ctx == null) {
                return invocation.proceed();
            }
            Object target = invocation.getThis();
            if (target == null || !matchesPackage(target.getClass().getName(), packages)) {
                return invocation.proceed();
            }
            long startNanos = System.nanoTime();
            try {
                return invocation.proceed();
            } finally {
                ctx.recordSpan(target.getClass().getSimpleName() + "." + invocation.getMethod().getName(),
                        System.nanoTime() - startNanos);
            }
        };
        return new DefaultPointcutAdvisor(pointcut, interceptor);
    }

    static boolean matchesPackage(String className, List<String> packages) {
        if (className == null || className.startsWith("io.github.iamkhs.traceboard.")) {
            return false;
        }
        if (packages == null || packages.isEmpty()) {
            return true;
        }
        for (String pkg : packages) {
            if (pkg == null || pkg.isBlank()) {
                continue;
            }
            String trimmed = pkg.trim();
            while (trimmed.endsWith(".")) {
                trimmed = trimmed.substring(0, trimmed.length() - 1);
            }
            if (!trimmed.isEmpty() && (className.equals(trimmed) || className.startsWith(trimmed + "."))) {
                return true;
            }
        }
        return false;
    }
}

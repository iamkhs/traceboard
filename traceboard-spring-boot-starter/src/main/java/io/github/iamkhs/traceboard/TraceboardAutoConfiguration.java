package io.github.iamkhs.traceboard;

import io.github.iamkhs.traceboard.logging.TraceboardLogbackInstaller;
import io.github.iamkhs.traceboard.security.TraceboardAuthFilter;
import io.github.iamkhs.traceboard.security.TraceboardTokenService;
import io.github.iamkhs.traceboard.tracing.TraceboardRequestFilter;
import io.github.iamkhs.traceboard.web.TraceboardController;
import io.github.iamkhs.traceboard.web.TraceboardExceptionHandler;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;

import javax.sql.DataSource;

/**
 * Main Spring Boot auto-configuration entry point for Traceboard.
 */
@AutoConfiguration
@EnableConfigurationProperties(TraceboardProperties.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(prefix = "traceboard", name = "enabled", havingValue = "true", matchIfMissing = true)
public class TraceboardAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public TraceboardTokenService traceboardTokenService(TraceboardProperties properties) {
        TraceboardLogbackInstaller.installIfNeeded(properties);
        return new TraceboardTokenService(properties);
    }

    @Bean
    public FilterRegistrationBean<TraceboardRequestFilter> traceboardRequestFilterRegistration(
            TraceboardProperties properties
    ) {
        FilterRegistrationBean<TraceboardRequestFilter> bean = new FilterRegistrationBean<>();
        bean.setFilter(new TraceboardRequestFilter(properties));
        bean.addUrlPatterns("/*");
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        bean.setName("traceboardRequestFilter");
        return bean;
    }

    @Bean
    public FilterRegistrationBean<TraceboardAuthFilter> traceboardAuthFilterRegistration(
            TraceboardProperties properties,
            TraceboardTokenService tokenService
    ) {
        String base = properties.normalizedBasePath();
        FilterRegistrationBean<TraceboardAuthFilter> bean = new FilterRegistrationBean<>();
        bean.setFilter(new TraceboardAuthFilter(properties, tokenService));
        bean.addUrlPatterns(base + "/api/*");
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 20);
        bean.setName("traceboardAuthFilter");
        return bean;
    }

    @Bean
    @ConditionalOnMissingBean
    public TraceboardController traceboardController(
            TraceboardProperties properties,
            TraceboardTokenService tokenService,
            Environment environment,
            ObjectProvider<DataSource> dataSourceProvider
    ) {
        return new TraceboardController(properties, tokenService, environment, dataSourceProvider);
    }

    @Bean
    @ConditionalOnMissingBean
    public TraceboardExceptionHandler traceboardExceptionHandler() {
        return new TraceboardExceptionHandler();
    }
}

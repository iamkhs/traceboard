package io.github.iamkhs.traceboard;

import io.github.iamkhs.traceboard.logging.LogEntryParser;
import io.github.iamkhs.traceboard.logging.LogTailReader;
import io.github.iamkhs.traceboard.metrics.TraceboardRequestMetrics;
import io.github.iamkhs.traceboard.security.InMemoryTokenRevocationStore;
import io.github.iamkhs.traceboard.security.LoginRateLimiter;
import io.github.iamkhs.traceboard.security.TokenRevocationStore;
import io.github.iamkhs.traceboard.security.TraceboardAuthFilter;
import io.github.iamkhs.traceboard.security.TraceboardTokenService;
import io.github.iamkhs.traceboard.security.TrustedProxyResolver;
import io.github.iamkhs.traceboard.service.TraceboardArchiveService;
import io.github.iamkhs.traceboard.service.TraceboardHealthService;
import io.github.iamkhs.traceboard.service.TraceboardLogQueryService;
import io.github.iamkhs.traceboard.service.TraceboardSummaryService;
import io.github.iamkhs.traceboard.tracing.TraceboardRequestFilter;
import io.github.iamkhs.traceboard.tracing.TraceboardTaskDecorator;
import io.github.iamkhs.traceboard.web.TraceboardController;
import io.github.iamkhs.traceboard.web.TraceboardExceptionHandler;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;

import javax.sql.DataSource;

/**
 * Main Spring Boot auto-configuration entry point for Traceboard.
 * Optional integrations (Logback, Spring JDBC, Spring AOP, Spring Security) live in their own
 * conditionally loaded auto-configurations so Traceboard boots cleanly without them.
 */
@AutoConfiguration
@EnableConfigurationProperties(TraceboardProperties.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(prefix = "traceboard", name = "enabled", havingValue = "true", matchIfMissing = true)
public class TraceboardAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public TokenRevocationStore traceboardTokenRevocationStore() {
        return new InMemoryTokenRevocationStore();
    }

    @Bean
    @ConditionalOnMissingBean
    public LoginRateLimiter traceboardLoginRateLimiter(TraceboardProperties properties) {
        return new LoginRateLimiter(properties.getSecurity().getRateLimit());
    }

    @Bean
    @ConditionalOnMissingBean
    public TrustedProxyResolver traceboardTrustedProxyResolver(TraceboardProperties properties) {
        return new TrustedProxyResolver(properties.getSecurity().getTrustedProxies());
    }

    @Bean
    @ConditionalOnMissingBean
    public TraceboardTokenService traceboardTokenService(
            TraceboardProperties properties,
            TokenRevocationStore revocationStore,
            LoginRateLimiter rateLimiter,
            Environment environment
    ) {
        return new TraceboardTokenService(properties, revocationStore, rateLimiter, environment);
    }

    @Bean
    @ConditionalOnMissingBean
    public TraceboardRequestMetrics traceboardRequestMetrics() {
        return new TraceboardRequestMetrics();
    }

    @Bean
    @ConditionalOnMissingBean
    public TraceboardTaskDecorator traceboardTaskDecorator() {
        return new TraceboardTaskDecorator();
    }

    @Bean
    @ConditionalOnMissingBean
    public LogTailReader traceboardLogTailReader() {
        return new LogTailReader();
    }

    @Bean
    @ConditionalOnMissingBean
    public LogEntryParser traceboardLogEntryParser(LogTailReader tailReader) {
        return new LogEntryParser(tailReader);
    }

    @Bean
    @ConditionalOnMissingBean
    public TraceboardArchiveService traceboardArchiveService(
            TraceboardProperties properties,
            LogTailReader tailReader,
            LogEntryParser entryParser
    ) {
        return new TraceboardArchiveService(properties, tailReader, entryParser);
    }

    @Bean
    @ConditionalOnMissingBean
    public TraceboardHealthService traceboardHealthService(
            ApplicationContext applicationContext,
            ObjectProvider<DataSource> dataSourceProvider
    ) {
        return new TraceboardHealthService(applicationContext, dataSourceProvider);
    }

    @Bean
    @ConditionalOnMissingBean
    public TraceboardSummaryService traceboardSummaryService(
            TraceboardProperties properties,
            Environment environment,
            ObjectProvider<DataSource> dataSourceProvider,
            TraceboardArchiveService archiveService,
            TraceboardHealthService healthService,
            TraceboardRequestMetrics requestMetrics
    ) {
        return new TraceboardSummaryService(
                properties, environment, dataSourceProvider, archiveService, healthService, requestMetrics
        );
    }

    @Bean
    @ConditionalOnMissingBean
    public TraceboardLogQueryService traceboardLogQueryService(
            TraceboardProperties properties,
            LogTailReader tailReader,
            LogEntryParser entryParser,
            TraceboardArchiveService archiveService
    ) {
        return new TraceboardLogQueryService(properties, tailReader, entryParser, archiveService);
    }

    @Bean
    public FilterRegistrationBean<TraceboardRequestFilter> traceboardRequestFilterRegistration(
            TraceboardProperties properties,
            TrustedProxyResolver proxyResolver,
            TraceboardRequestMetrics requestMetrics
    ) {
        FilterRegistrationBean<TraceboardRequestFilter> bean = new FilterRegistrationBean<>();
        bean.setFilter(new TraceboardRequestFilter(properties, proxyResolver, requestMetrics));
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
        bean.addUrlPatterns(base, base + "/*");
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 20);
        bean.setName("traceboardAuthFilter");
        return bean;
    }

    @Bean
    @ConditionalOnMissingBean
    public TraceboardController traceboardController(
            TraceboardProperties properties,
            TraceboardTokenService tokenService,
            TrustedProxyResolver proxyResolver,
            TraceboardSummaryService summaryService,
            TraceboardLogQueryService logQueryService,
            TraceboardArchiveService archiveService
    ) {
        return new TraceboardController(
                properties, tokenService, proxyResolver, summaryService, logQueryService, archiveService
        );
    }

    @Bean
    @ConditionalOnMissingBean
    public TraceboardExceptionHandler traceboardExceptionHandler() {
        return new TraceboardExceptionHandler();
    }
}

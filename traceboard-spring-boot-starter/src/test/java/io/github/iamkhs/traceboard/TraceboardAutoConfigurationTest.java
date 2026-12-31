package io.github.iamkhs.traceboard;

import ch.qos.logback.classic.LoggerContext;
import com.zaxxer.hikari.HikariDataSource;
import io.github.iamkhs.traceboard.logging.TraceboardLogbackAutoConfiguration;
import io.github.iamkhs.traceboard.security.TraceboardSecurityAutoConfiguration;
import io.github.iamkhs.traceboard.security.TraceboardTokenService;
import io.github.iamkhs.traceboard.service.TraceboardHealthService;
import io.github.iamkhs.traceboard.service.TraceboardSummaryService;
import io.github.iamkhs.traceboard.tracing.TraceboardJdbcTracingAutoConfiguration;
import io.github.iamkhs.traceboard.tracing.TraceboardServiceTracingAutoConfiguration;
import io.github.iamkhs.traceboard.web.TraceboardController;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.security.web.SecurityFilterChain;

import static org.assertj.core.api.Assertions.assertThat;

class TraceboardAutoConfigurationTest {

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    TraceboardAutoConfiguration.class,
                    TraceboardLogbackAutoConfiguration.class,
                    TraceboardJdbcTracingAutoConfiguration.class,
                    TraceboardServiceTracingAutoConfiguration.class,
                    TraceboardSecurityAutoConfiguration.class
            ))
            .withPropertyValues("traceboard.auto-configure-logback=false");

    @Test
    void registersBeansByDefault() {
        runner.run(ctx -> {
            assertThat(ctx).hasSingleBean(TraceboardController.class);
            assertThat(ctx).hasSingleBean(TraceboardTokenService.class);
            assertThat(ctx).hasSingleBean(TraceboardSummaryService.class);
            assertThat(ctx).hasSingleBean(TraceboardHealthService.class);
        });
    }

    @Test
    void backsOffWhenDisabled() {
        runner.withPropertyValues("traceboard.enabled=false")
                .run(ctx -> {
                    assertThat(ctx).doesNotHaveBean(TraceboardController.class);
                    assertThat(ctx).doesNotHaveBean(TraceboardTokenService.class);
                    assertThat(ctx).doesNotHaveBean(TraceboardSummaryService.class);
                });
    }

    @Test
    void bootsCleanlyWithoutOptionalLogbackJdbcAopAndSecurity() {
        runner.withClassLoader(new FilteredClassLoader(
                        LoggerContext.class,
                        DelegatingDataSource.class,
                        MethodInterceptor.class,
                        SecurityFilterChain.class
                ))
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx).hasSingleBean(TraceboardController.class);
                    assertThat(ctx).hasSingleBean(TraceboardSummaryService.class);
                    assertThat(ctx).doesNotHaveBean(TraceboardLogbackAutoConfiguration.class);
                    assertThat(ctx).doesNotHaveBean(TraceboardJdbcTracingAutoConfiguration.class);
                    assertThat(ctx).doesNotHaveBean(TraceboardServiceTracingAutoConfiguration.class);
                    assertThat(ctx).doesNotHaveBean(TraceboardSecurityAutoConfiguration.class);
                });
    }

    @Test
    void preservesConcreteHikariDataSourceBeanTypeWhenProxied() {
        runner.withBean(HikariDataSource.class, HikariDataSource::new)
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx).hasSingleBean(HikariDataSource.class);
                    HikariDataSource bean = ctx.getBean(HikariDataSource.class);
                    assertThat(bean).isInstanceOf(HikariDataSource.class);
                    assertThat(bean).isInstanceOf(TraceboardJdbcTracingAutoConfiguration.TraceboardProxiedDataSource.class);
                });
    }
}

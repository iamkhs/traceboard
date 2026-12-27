package io.github.iamkhs.traceboard;

import io.github.iamkhs.traceboard.security.TraceboardTokenService;
import io.github.iamkhs.traceboard.web.TraceboardController;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class TraceboardAutoConfigurationTest {

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TraceboardAutoConfiguration.class))
            .withPropertyValues("traceboard.auto-configure-logback=false");

    @Test
    void registersBeansByDefault() {
        runner.run(ctx -> {
            assertThat(ctx).hasSingleBean(TraceboardController.class);
            assertThat(ctx).hasSingleBean(TraceboardTokenService.class);
        });
    }

    @Test
    void backsOffWhenDisabled() {
        runner.withPropertyValues("traceboard.enabled=false")
                .run(ctx -> {
                    assertThat(ctx).doesNotHaveBean(TraceboardController.class);
                    assertThat(ctx).doesNotHaveBean(TraceboardTokenService.class);
                });
    }
}

package io.github.iamkhs.traceboard.logging;

import ch.qos.logback.classic.LoggerContext;
import io.github.iamkhs.traceboard.TraceboardProperties;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * Isolated Logback auto-configuration so applications using Log4j2 or other SLF4J backends
 * without {@code logback-classic} on the classpath never fail with {@code NoClassDefFoundError}.
 */
@AutoConfiguration
@EnableConfigurationProperties(TraceboardProperties.class)
@ConditionalOnClass(LoggerContext.class)
@ConditionalOnProperty(prefix = "traceboard", name = "enabled", havingValue = "true", matchIfMissing = true)
public class TraceboardLogbackAutoConfiguration {

    public TraceboardLogbackAutoConfiguration(TraceboardProperties properties) {
        TraceboardLogbackInstaller.installIfNeeded(properties);
    }
}

package io.github.iamkhs.traceboard.logging;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.encoder.LayoutWrappingEncoder;
import ch.qos.logback.core.rolling.RollingFileAppender;
import ch.qos.logback.core.rolling.SizeAndTimeBasedRollingPolicy;
import ch.qos.logback.core.util.FileSize;
import io.github.iamkhs.traceboard.TraceboardProperties;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

/**
 * Programmatically attaches Traceboard's rolling JSON file appender to Logback's ROOT logger
 * so host applications require zero {@code logback-spring.xml} edits.
 */
public final class TraceboardLogbackInstaller {

    public static final String APPENDER_NAME = "TRACEBOARD_JSON_FILE";

    private TraceboardLogbackInstaller() {
    }

    public static void installIfNeeded(TraceboardProperties properties) {
        if (!properties.isAutoConfigureLogback()) {
            return;
        }
        if (!(LoggerFactory.getILoggerFactory() instanceof LoggerContext context)) {
            return;
        }
        Logger root = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        if (root.getAppender(APPENDER_NAME) != null) {
            return;
        }

        Path logDir = Path.of(properties.getLogDir()).toAbsolutePath().normalize();
        Path activeFile = logDir.resolve("app-json.log");
        Path archivePattern = logDir.resolve("archive").resolve("app-json-%d{yyyy-MM-dd}.%i.log.gz");

        RollingFileAppender<ILoggingEvent> appender = new RollingFileAppender<>();
        appender.setContext(context);
        appender.setName(APPENDER_NAME);
        appender.setFile(activeFile.toString());

        SizeAndTimeBasedRollingPolicy<ILoggingEvent> policy = new SizeAndTimeBasedRollingPolicy<>();
        policy.setContext(context);
        policy.setParent(appender);
        policy.setFileNamePattern(archivePattern.toString());
        policy.setMaxFileSize(FileSize.valueOf("50MB"));
        policy.setMaxHistory(30);
        policy.setTotalSizeCap(FileSize.valueOf("2GB"));
        policy.start();

        JsonLogLayout layout = new JsonLogLayout();
        layout.setContext(context);
        layout.start();

        LayoutWrappingEncoder<ILoggingEvent> encoder = new LayoutWrappingEncoder<>();
        encoder.setContext(context);
        encoder.setLayout(layout);
        encoder.setCharset(StandardCharsets.UTF_8);
        encoder.start();

        appender.setRollingPolicy(policy);
        appender.setEncoder(encoder);
        appender.start();

        root.addAppender(appender);
    }
}

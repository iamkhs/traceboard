package io.github.iamkhs.traceboard;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * Configuration properties for Traceboard ({@code traceboard.*}).
 */
@ConfigurationProperties(prefix = "traceboard")
public class TraceboardProperties {

    private boolean enabled = true;
    private String basePath = "/traceboard";
    private String appName = "";
    private String logDir = "logs";
    private boolean autoConfigureLogback = true;
    private long slowThresholdMs = 500L;
    private List<String> tracePackages = new ArrayList<>();
    private Auth auth = new Auth();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getBasePath() {
        return basePath;
    }

    public void setBasePath(String basePath) {
        this.basePath = basePath;
    }

    /**
     * Normalized base path starting with '/' and without a trailing '/' (never empty unless root).
     */
    public String normalizedBasePath() {
        String p = (basePath == null || basePath.isBlank()) ? "/traceboard" : basePath.trim();
        if (!p.startsWith("/")) {
            p = "/" + p;
        }
        while (p.length() > 1 && p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return p;
    }

    public String getAppName() {
        return appName;
    }

    public void setAppName(String appName) {
        this.appName = appName;
    }

    public String getLogDir() {
        return logDir;
    }

    public void setLogDir(String logDir) {
        this.logDir = logDir;
    }

    public boolean isAutoConfigureLogback() {
        return autoConfigureLogback;
    }

    public void setAutoConfigureLogback(boolean autoConfigureLogback) {
        this.autoConfigureLogback = autoConfigureLogback;
    }

    public long getSlowThresholdMs() {
        return slowThresholdMs;
    }

    public void setSlowThresholdMs(long slowThresholdMs) {
        this.slowThresholdMs = slowThresholdMs;
    }

    public List<String> getTracePackages() {
        return tracePackages;
    }

    public void setTracePackages(List<String> tracePackages) {
        this.tracePackages = tracePackages != null ? tracePackages : new ArrayList<>();
    }

    public Auth getAuth() {
        return auth;
    }

    public void setAuth(Auth auth) {
        this.auth = auth != null ? auth : new Auth();
    }

    public static class Auth {
        private String username = "traceboard";
        private String password = "change-me-in-prod";
        private long tokenTtlMinutes = 480L;
        private String secret = "";

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }

        public long getTokenTtlMinutes() {
            return tokenTtlMinutes;
        }

        public void setTokenTtlMinutes(long tokenTtlMinutes) {
            this.tokenTtlMinutes = tokenTtlMinutes;
        }

        public String getSecret() {
            return secret;
        }

        public void setSecret(String secret) {
            this.secret = secret;
        }
    }
}

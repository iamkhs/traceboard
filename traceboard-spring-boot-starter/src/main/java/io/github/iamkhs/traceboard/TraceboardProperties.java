package io.github.iamkhs.traceboard;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * Configuration properties for Traceboard ({@code traceboard.*}).
 */
@ConfigurationProperties(prefix = "traceboard")
public class TraceboardProperties {

    public static final String DEFAULT_PASSWORD = "change-me-in-prod";

    private boolean enabled = true;
    private String basePath = "/traceboard";
    private String appName = "";
    private String logDir = "logs";
    private boolean autoConfigureLogback = true;
    private long slowThresholdMs = 500L;
    private List<String> tracePackages = new ArrayList<>();
    private Auth auth = new Auth();
    private Security security = new Security();
    private Tracing tracing = new Tracing();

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

    public Security getSecurity() {
        return security;
    }

    public void setSecurity(Security security) {
        this.security = security != null ? security : new Security();
    }

    public Tracing getTracing() {
        return tracing;
    }

    public void setTracing(Tracing tracing) {
        this.tracing = tracing != null ? tracing : new Tracing();
    }

    public static class Auth {
        private String username = "traceboard";
        private String password = DEFAULT_PASSWORD;
        private long tokenTtlMinutes = 480L;
        private String secret = "";
        private boolean allowDefaultCredentials = false;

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

        public boolean isAllowDefaultCredentials() {
            return allowDefaultCredentials;
        }

        public void setAllowDefaultCredentials(boolean allowDefaultCredentials) {
            this.allowDefaultCredentials = allowDefaultCredentials;
        }
    }

    public static class Security {
        private List<String> trustedProxies = new ArrayList<>();
        private RateLimit rateLimit = new RateLimit();

        public List<String> getTrustedProxies() {
            return trustedProxies;
        }

        public void setTrustedProxies(List<String> trustedProxies) {
            this.trustedProxies = trustedProxies != null ? trustedProxies : new ArrayList<>();
        }

        public RateLimit getRateLimit() {
            return rateLimit;
        }

        public void setRateLimit(RateLimit rateLimit) {
            this.rateLimit = rateLimit != null ? rateLimit : new RateLimit();
        }
    }

    public static class RateLimit {
        private int maxAttempts = 5;
        private long windowSeconds = 300L;
        private int maxTrackedClients = 10_000;

        public int getMaxAttempts() {
            return maxAttempts;
        }

        public void setMaxAttempts(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }

        public long getWindowSeconds() {
            return windowSeconds;
        }

        public void setWindowSeconds(long windowSeconds) {
            this.windowSeconds = windowSeconds;
        }

        public int getMaxTrackedClients() {
            return maxTrackedClients;
        }

        public void setMaxTrackedClients(int maxTrackedClients) {
            this.maxTrackedClients = maxTrackedClients;
        }
    }

    public static class Tracing {
        private boolean jdbcEnabled = true;
        private int nPlusOneTotalThreshold = 15;
        private int nPlusOneRepeatThreshold = 5;

        public boolean isJdbcEnabled() {
            return jdbcEnabled;
        }

        public void setJdbcEnabled(boolean jdbcEnabled) {
            this.jdbcEnabled = jdbcEnabled;
        }

        public int getNPlusOneTotalThreshold() {
            return nPlusOneTotalThreshold;
        }

        public void setNPlusOneTotalThreshold(int nPlusOneTotalThreshold) {
            this.nPlusOneTotalThreshold = nPlusOneTotalThreshold;
        }

        public int getNPlusOneRepeatThreshold() {
            return nPlusOneRepeatThreshold;
        }

        public void setNPlusOneRepeatThreshold(int nPlusOneRepeatThreshold) {
            this.nPlusOneRepeatThreshold = nPlusOneRepeatThreshold;
        }
    }
}

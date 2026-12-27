# Traceboard

Zero-overhead, plug-and-play developer log viewer, JVM/HikariCP health monitor, and slow-request SQL/N+1 latency tracer for **Spring Boot 3.4+ and 4.x**.

No Docker, no Grafana, no Loki, no Elasticsearch, and **zero Jackson dependency** inside the starter so a single JAR drops cleanly into both Jackson 2 (Spring Boot 3.x) and Jackson 3 (Spring Boot 4.x) applications.

## Features

- **Zero-config JSON log ingestion:** Automatically attaches a rolling JSON file appender (`logs/app-json.log`, 50 MB / 30-day `.gz` retention) on startup — no `logback-spring.xml` edits needed.
- **Zero-overhead slow-request tracer:** Lightweight `ThreadLocal` tracer wraps JDBC statements and `@Service` spans only during active non-quiet requests; emits **zero extra log lines** on fast requests and embeds `trace` breakdown (`dbMs`, `appMs`, `sqlCount`, `nPlusOneSuspected`, top 5 spans, top 5 normalized SQL queries) only when `elapsedMs >= slowThresholdMs`.
- **Date-routed bounded streaming range search:** Fast 4 MB reverse-tail for live polling (`recent` mode, with a shortcut for live `15m`/`1h` windows) and automatic `.gz` archive routing for historical `from`/`to` searches with timestamp fast-path skipping, early-exit past `to`, and `200,000`-line / `3,000 ms` safety caps.
- **Isolated authentication & security:** Self-contained HMAC-SHA256 token signer with server-side `jti` revocation and per-IP brute-force rate limiting (5 attempts / 5 min -> `429`), supporting plain or BCrypt passwords. Works with Spring Security (via a scoped `@Order(HIGHEST_PRECEDENCE)` filter chain) or without it.
- **Standalone developer UI:** Light-mode master-detail console served at `/traceboard` using relative URLs (works under any `server.servlet.context-path`), `Inter` + `JetBrains Mono`, 12-hour timestamps, keyboard shortcuts, and pure 7-bit ASCII.

## Quickstart

### Option A: JitPack (Recommended — Zero Auth Setup)

Add JitPack and the starter dependency to any Spring Boot 3.4+ or 4.x `pom.xml`:

```xml
<repositories>
    <repository>
        <id>jitpack.io</id>
        <url>https://jitpack.io</url>
    </repository>
</repositories>

<dependencies>
    <dependency>
        <groupId>com.github.iamkhs.traceboard</groupId>
        <artifactId>traceboard-spring-boot-starter</artifactId>
        <version>v0.1.0</version>
    </dependency>
</dependencies>
```

### Option B: Local Maven Install

Run `mvn install -DskipTests` in this repo, then add:

```xml
<dependency>
    <groupId>io.github.iamkhs</groupId>
    <artifactId>traceboard-spring-boot-starter</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

Set credentials via environment variables (recommended for staging/production):

```bash
TRACEBOARD_AUTH_USERNAME=opsadmin
TRACEBOARD_AUTH_PASSWORD=<bcrypt-hash-or-strong-password>
TRACEBOARD_SLOW_THRESHOLD_MS=500
```

Start your app and open: `http://localhost:8080/traceboard` (or `<context-path>/traceboard`).

## Configuration Reference

| Property | Env Var | Default | Description |
| --- | --- | --- | --- |
| `traceboard.enabled` | `TRACEBOARD_ENABLED` | `true` | Master kill switch |
| `traceboard.base-path` | `TRACEBOARD_BASE_PATH` | `/traceboard` | Console mount path |
| `traceboard.app-name` | `TRACEBOARD_APP_NAME` | `spring.application.name` | Displayed app badge |
| `traceboard.log-dir` | `TRACEBOARD_LOG_DIR` | `logs` | Directory for `app-json.log` and `archive/` |
| `traceboard.auto-configure-logback` | `TRACEBOARD_AUTO_CONFIGURE_LOGBACK` | `true` | Auto-attach rolling JSON file appender |
| `traceboard.slow-threshold-ms` | `TRACEBOARD_SLOW_THRESHOLD_MS` | `500` | Latency threshold for embedding `trace` JSON |
| `traceboard.trace-packages` | `TRACEBOARD_TRACE_PACKAGES` | auto-detected root package | Packages scanned for `@Service` spans |
| `traceboard.auth.username` | `TRACEBOARD_AUTH_USERNAME` | `traceboard` | Console login username |
| `traceboard.auth.password` | `TRACEBOARD_AUTH_PASSWORD` | `change-me-in-prod` | Plain text or BCrypt (`$2a$`/`$2b$`/`$2y$`) |
| `traceboard.auth.token-ttl-minutes` | `TRACEBOARD_AUTH_TOKEN_TTL_MINUTES` | `480` | Signed token lifetime |
| `traceboard.auth.secret` | `TRACEBOARD_AUTH_SECRET` | random per boot | Optional HMAC-SHA256 secret (32+ chars recommended) |

## Run the Sample App

```bash
mvn test
mvn -pl traceboard-sample spring-boot:run
```

Then open `http://localhost:8080/traceboard` (user: `traceboard`, pass: `demo-pass`), hit `/demo/fast` and `/demo/slow`, and inspect the latency trace in real time.

## Spring Boot 3.4+ and 4.x Compatibility

Traceboard intentionally avoids importing `com.fasterxml.jackson.*` (Jackson 2) and `tools.jackson.*` (Jackson 3). Controller endpoints return plain Java `Map`/`List` structures serialized by the host app's configured `HttpMessageConverter`, while log line parsing uses a tiny built-in RFC-8259 parser (`SimpleJson`). Compiled with `--release 17` for Java 17 and 21+.

## License

MIT License - Copyright (c) 2026 iamkhs.

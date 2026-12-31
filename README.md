# Traceboard

[![CI](https://github.com/iamkhs/traceboard/actions/workflows/ci.yml/badge.svg)](https://github.com/iamkhs/traceboard/actions/workflows/ci.yml)
[![JitPack](https://jitpack.io/v/iamkhs/traceboard.svg)](https://jitpack.io/#iamkhs/traceboard)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

Low-overhead, plug-and-play developer log viewer, JVM/HikariCP health monitor, and slow-request SQL/N+1 latency tracer for **Spring Boot 3.4+ and 4.x**.

No Docker, no Grafana, no Loki, no Elasticsearch, and **zero Jackson dependency** inside the starter — one JAR drops cleanly into both Spring Boot 3.x (Jackson 2) and Spring Boot 4.x (Jackson 3) projects.

![Traceboard Slow Request and N+1 SQL Breakdown](docs/screenshots/03-slow-n-plus-one-trace.png)

---

## Quickstart (3 Steps)

### Step 1: Add the dependency

**Maven (`pom.xml`)**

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
        <version>v0.1.2</version>
    </dependency>
</dependencies>
```

**Gradle (`build.gradle`)**

```gradle
repositories {
    mavenCentral()
    maven { url 'https://jitpack.io' }
}

dependencies {
    implementation 'com.github.iamkhs.traceboard:traceboard-spring-boot-starter:v0.1.2'
}
```

### Step 2: Configure credentials *(required in `prod` / `production` profiles)*

Spring Boot binds `traceboard.*` from **YAML**, **`.properties`**, or **environment variables** — pick whichever your project already uses. (Environment variables automatically override YAML/properties in production.)

**`application.yml`**

```yaml
traceboard:
  auth:
    username: opsadmin
    password: your-strong-password   # or a BCrypt hash ($2a$/$2b$/$2y$)
  slow-threshold-ms: 500
```

**`application.properties`**

```properties
traceboard.auth.username=opsadmin
traceboard.auth.password=your-strong-password
traceboard.slow-threshold-ms=500
```

**Environment variables** *(recommended for staging/prod)*

```bash
TRACEBOARD_AUTH_USERNAME=opsadmin
TRACEBOARD_AUTH_PASSWORD=<bcrypt-hash-or-strong-password>
TRACEBOARD_SLOW_THRESHOLD_MS=500
```

### Step 3: Start your app & open Traceboard

Visit:

```text
http://localhost:8080/traceboard
```

*(If your app sets `server.servlet.context-path`, e.g. `/api`, open `http://localhost:8080/api/traceboard`.)*

In non-production profiles, if you skipped Step 2, sign in with the default credentials:
- **Username:** `traceboard`
- **Password:** `change-me-in-prod`

> **Production safeguard:** When a `prod` or `production` Spring profile is active, Traceboard refuses to start with the default password unless `traceboard.auth.allow-default-credentials=true` is explicitly set.

---

## Features

- **Zero-config non-blocking JSON logs:** Auto-attaches a rolling JSON file appender wrapped in a non-blocking `AsyncAppender` (`logs/app-json.log`, 50 MB / 30-day `.gz` retention, `neverBlock=true`) on startup when Logback is present — disk I/O spikes never block HTTP request threads. Apps using Log4j2 or without Logback/JDBC/AOP boot cleanly via isolated conditional auto-configurations.
- **Low-overhead slow-request tracer:** Lazily allocated, thread-safe `ThreadLocal` tracer wraps JDBC statements (preserving concrete `HikariDataSource` bean types via CGLIB when AOP is present) and `@Service` spans only on active non-quiet requests, with **zero trace-JSON allocation** on fast requests. Masks single-quoted SQL string literals to prevent PII leaks, embeds a bounded top-K `trace` breakdown on slow requests, and provides `TraceboardTaskDecorator` for `@Async` / `CompletableFuture` propagation.
- **In-memory P50 / P95 / P99 latency histogram:** Fixed-memory (`~300 B`), lock-free `TraceboardRequestMetrics` tracks real since-boot HTTP percentiles and status counts with zero disk reads on `/api/summary` polls.
- **Production-grade health checks (no Actuator required):** Automatically delegates to Spring Boot Actuator's `HealthEndpoint` when present; otherwise runs built-in checks (10s-cached JDBC `Connection.isValid(2)` probe, HikariCP waiting-thread check, log-disk free space, and JVM heap pressure) to report `UP`, `DEGRADED`, or `DOWN`.
- **Fast recent & `.gz` range search:** Serves live polling from a bounded 4 MB reverse-tail (`recent` mode, with a fast-tail shortcut for `15m`/`1h`) and routes `from`/`to` queries straight to date-matched `.gz` archives with early-exit scanning and `200,000`-line / `3,000 ms` safety caps. Log/archive downloads stream via `FileSystemResource`.
- **Defense-in-depth isolated security:** Deny-by-default auth filter on `${basePath}/*` (blocking `..`, `//`, `;` traversal tricks), strict `script-src 'self'` CSP + `X-Frame-Options: DENY` + `Referrer-Policy: no-referrer`, HMAC-SHA256 tokens (32+ byte secret validation, 4 KB token cap), pluggable `TokenRevocationStore`, bounded self-pruning per-IP login rate limiter, and `trusted-proxies` CIDR filtering.
- **Offline-safe modular UI:** Clean light and dark mode master-detail console split into plain HTML/CSS/ES-module static files (zero npm build step, zero external font/CDN requests), color-coded HTTP method badges (`GET`/`POST`/`PUT`/`PATCH`/`DELETE`), 12-hour timestamps, keyboard shortcuts (`/` search, `Up/Down` step, `Esc` close), `+-5m` incident window picker, and one-click `Copy trace`.

---

## All Configuration Options *(all optional in local dev)*

| YAML / Property | Env Var | Default | What it does |
| --- | --- | --- | --- |
| `traceboard.enabled` | `TRACEBOARD_ENABLED` | `true` | Turn Traceboard completely on/off |
| `traceboard.base-path` | `TRACEBOARD_BASE_PATH` | `/traceboard` | Mount path for the UI and API |
| `traceboard.app-name` | `TRACEBOARD_APP_NAME` | `spring.application.name` | App name badge in header |
| `traceboard.log-dir` | `TRACEBOARD_LOG_DIR` | `logs` | Directory for `app-json.log` and `archive/` |
| `traceboard.auto-configure-logback` | `TRACEBOARD_AUTO_CONFIGURE_LOGBACK` | `true` | Auto-attach rolling JSON file appender |
| `traceboard.slow-threshold-ms` | `TRACEBOARD_SLOW_THRESHOLD_MS` | `500` | Threshold for attaching SQL/service trace |
| `traceboard.trace-packages` | `TRACEBOARD_TRACE_PACKAGES` | auto-detected | Packages timed for `@Service` spans |
| `traceboard.tracing.jdbc-enabled` | `TRACEBOARD_TRACING_JDBC_ENABLED` | `true` | Enable/disable JDBC SQL tracing |
| `traceboard.tracing.n-plus-one-total-threshold` | `TRACEBOARD_TRACING_N_PLUS_ONE_TOTAL_THRESHOLD` | `15` | Total SQL count threshold for N+1 warning |
| `traceboard.tracing.n-plus-one-repeat-threshold` | `TRACEBOARD_TRACING_N_PLUS_ONE_REPEAT_THRESHOLD` | `5` | Repeated normalized SQL threshold for N+1 warning |
| `traceboard.auth.username` | `TRACEBOARD_AUTH_USERNAME` | `traceboard` | Login username |
| `traceboard.auth.password` | `TRACEBOARD_AUTH_PASSWORD` | `change-me-in-prod` | Plain text or BCrypt hash |
| `traceboard.auth.allow-default-credentials` | `TRACEBOARD_AUTH_ALLOW_DEFAULT_CREDENTIALS` | `false` | Allow default password in `prod`/`production` profiles |
| `traceboard.auth.token-ttl-minutes` | `TRACEBOARD_AUTH_TOKEN_TTL_MINUTES` | `480` | Session token lifetime |
| `traceboard.auth.secret` | `TRACEBOARD_AUTH_SECRET` | random 32B per boot | Optional HMAC secret (min 32 UTF-8 bytes) |
| `traceboard.security.trusted-proxies` | `TRACEBOARD_SECURITY_TRUSTED_PROXIES` | empty | Trusted reverse-proxy IPs/CIDRs allowed to set `X-Forwarded-For` |
| `traceboard.security.rate-limit.max-attempts` | `TRACEBOARD_SECURITY_RATE_LIMIT_MAX_ATTEMPTS` | `5` | Failed logins before `429` lockout |
| `traceboard.security.rate-limit.window-seconds` | `TRACEBOARD_SECURITY_RATE_LIMIT_WINDOW_SECONDS` | `300` | Sliding window for failed logins |
| `traceboard.security.rate-limit.max-tracked-clients` | `TRACEBOARD_SECURITY_RATE_LIMIT_MAX_TRACKED_CLIENTS` | `10000` | Max IP entries retained in rate limiter |

> **Local build alternative:** To test unreleased local changes, run `mvn install -DskipTests` in this repo and depend on `io.github.iamkhs:traceboard-spring-boot-starter:0.1.0-SNAPSHOT`.

---

## Screenshots

| Console Overview & Health Header | Error & Stack Trace Inspector |
| --- | --- |
| ![Traceboard Overview](docs/screenshots/02-overview.png) | ![Traceboard Error Stack Trace](docs/screenshots/04-error-stacktrace.png) |

<details>
<summary>Built-in Sign-In Screen</summary>

![Traceboard Login](docs/screenshots/01-login.png)

</details>

---

## Run the Sample App

```bash
mvn test
mvn -pl traceboard-sample spring-boot:run
```

Open `http://localhost:8080/traceboard` (`traceboard` / `demo-pass`), then hit a few sample endpoints to see Traceboard in action:
- `GET /api/orders/1` — fast `200` request (zero trace overhead)
- `GET /api/orders` — slow request with `19` SQL queries and **N+1 suspected** breakdown
- `POST /api/coupons/apply` — `422` validation warning
- `POST /api/payments/charge/7` — `500` error with formatted Java stack trace
- `GET /demo/fast` and `GET /demo/slow` — minimal latency endpoints

## Spring Boot 3.4+ and 4.x Compatibility

Traceboard avoids importing `com.fasterxml.jackson.*` (Jackson 2) and `tools.jackson.*` (Jackson 3). REST endpoints return plain Java `Map`/`List` objects serialized by the host app's `HttpMessageConverter`, while log parsing uses a built-in RFC-8259 parser (`SimpleJson`). Compiled with `--release 17` for Java 17 and 21+.

## License

MIT License - Copyright (c) 2026 iamkhs.
Bundled `Inter` and `JetBrains Mono` `.woff2` fonts are licensed under the SIL Open Font License 1.1 (OFL-1.1).

# Traceboard

[![JitPack](https://jitpack.io/v/iamkhs/traceboard.svg)](https://jitpack.io/#iamkhs/traceboard)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

Zero-overhead, plug-and-play developer log viewer, JVM/HikariCP health monitor, and slow-request SQL/N+1 latency tracer for **Spring Boot 3.4+ and 4.x**.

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
        <version>v0.1.1</version>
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
    implementation 'com.github.iamkhs.traceboard:traceboard-spring-boot-starter:v0.1.1'
}
```

### Step 2: Configure credentials *(optional in local dev)*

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

If you skipped Step 2, sign in with the default credentials:
- **Username:** `traceboard`
- **Password:** `change-me-in-prod`

---

## Features

- **Zero-config JSON logs:** Auto-attaches a rolling JSON file appender (`logs/app-json.log`, 50 MB / 30-day `.gz` retention) on startup — no `logback-spring.xml` edits needed.
- **Zero-overhead slow-request tracer:** Lightweight `ThreadLocal` tracer wraps JDBC statements and `@Service` spans only on active non-quiet requests. Emits **zero extra log lines** on fast requests; embeds `trace` breakdown (`dbMs`, `appMs`, `sqlCount`, `nPlusOneSuspected`, top 5 spans, top 5 SQL queries) only when `elapsedMs >= slowThresholdMs`.
- **Fast recent & `.gz` range search:** Serves live polling from a bounded 4 MB reverse-tail (`recent` mode, with a fast-tail shortcut for `15m`/`1h`) and routes `from`/`to` queries straight to date-matched `.gz` archives with early-exit scanning and `200,000`-line / `3,000 ms` safety caps.
- **Isolated security:** Built-in HMAC-SHA256 tokens with server-side revocation and per-IP brute-force rate limiting (5 attempts / 5 min -> `429`). Works cleanly both with Spring Security and without it.
- **Developer-focused UI:** Clean light-mode master-detail console (`Inter` + `JetBrains Mono`), 12-hour timestamps, keyboard shortcuts (`/` search, `Up/Down` step, `Esc` close), `+-5m` incident window picker, and one-click `Copy trace`.

---

## All Configuration Options *(all optional)*

| YAML / Property | Env Var | Default | What it does |
| --- | --- | --- | --- |
| `traceboard.enabled` | `TRACEBOARD_ENABLED` | `true` | Turn Traceboard completely on/off |
| `traceboard.base-path` | `TRACEBOARD_BASE_PATH` | `/traceboard` | Mount path for the UI and API |
| `traceboard.app-name` | `TRACEBOARD_APP_NAME` | `spring.application.name` | App name badge in header |
| `traceboard.log-dir` | `TRACEBOARD_LOG_DIR` | `logs` | Directory for `app-json.log` and `archive/` |
| `traceboard.auto-configure-logback` | `TRACEBOARD_AUTO_CONFIGURE_LOGBACK` | `true` | Auto-attach rolling JSON file appender |
| `traceboard.slow-threshold-ms` | `TRACEBOARD_SLOW_THRESHOLD_MS` | `500` | Threshold for attaching SQL/service trace |
| `traceboard.trace-packages` | `TRACEBOARD_TRACE_PACKAGES` | auto-detected | Packages timed for `@Service` spans |
| `traceboard.auth.username` | `TRACEBOARD_AUTH_USERNAME` | `traceboard` | Login username |
| `traceboard.auth.password` | `TRACEBOARD_AUTH_PASSWORD` | `change-me-in-prod` | Plain text or BCrypt hash |
| `traceboard.auth.token-ttl-minutes` | `TRACEBOARD_AUTH_TOKEN_TTL_MINUTES` | `480` | Session token lifetime |
| `traceboard.auth.secret` | `TRACEBOARD_AUTH_SECRET` | random per boot | Optional HMAC secret (32+ chars) |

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

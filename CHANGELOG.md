# Changelog

All notable changes to Traceboard are documented in this file.

## [v0.1.2] - 2026-12-31

### Security
- **Trusted proxy CIDR filtering (`traceboard.security.trusted-proxies`):** `X-Forwarded-For` and `X-Real-IP` headers are now trusted only when the remote address matches a configured trusted proxy IP or CIDR range, preventing IP spoofing against login rate limiting.
- **Bounded, self-pruning login rate limiter (`LoginRateLimiter`):** Configurable `max-attempts`, `window-seconds`, and `max-tracked-clients` with automatic expired-entry cleanup and bounded eviction to prevent memory growth under IP rotation.
- **Signing secret validation:** Enforces a minimum of 32 UTF-8 bytes when `traceboard.auth.secret` is explicitly configured.
- **Production default-credential safeguard:** Fails startup when a `prod` or `production` Spring profile is active with the default password (`change-me-in-prod`) unless `traceboard.auth.allow-default-credentials=true` is explicitly set.
- **Pluggable token revocation (`TokenRevocationStore`):** Extracted `TokenRevocationStore` interface with `InMemoryTokenRevocationStore` as the `@ConditionalOnMissingBean` default so multi-instance deployments can plug in Redis or JDBC.

### Added
- **Production-grade application health checks (`TraceboardHealthService`):** Automatically delegates to Spring Boot Actuator's `HealthEndpoint` when available (`healthSource: "actuator"`), or runs built-in checks (`healthSource: "builtin"` — 10s-cached JDBC `Connection.isValid(2)` probe, HikariCP waiting-thread check, log-disk free space, and JVM heap pressure) to report `UP`, `DEGRADED`, or `DOWN` with per-component status details.
- **Optional Dark Mode theme:** Added a light/dark mode toggle in the topbar with `localStorage` persistence and pre-paint initialization (zero flash on reload).
- **Color-coded HTTP method badges:** Added Swagger/OpenAPI-style color coding for `GET`, `POST`, `PUT`, `PATCH`, `DELETE`, and neutral fallback for `OPTIONS`/`HEAD` in both light and dark themes.
- **Configurable N+1 thresholds:** Added `traceboard.tracing.n-plus-one-total-threshold` (default `15`) and `traceboard.tracing.n-plus-one-repeat-threshold` (default `5`).

### Improved
- **Optional dependency isolation (Spring Boot 3.4+ & 4.x):** Split Logback, Spring JDBC, Spring AOP, and Spring Security integrations into independent conditional auto-configurations, removed direct `DelegatingDataSource` references from summary/controller code, and added `FilteredClassLoader` tests proving startup succeeds without any of those optional dependencies.
- **Top-K slow span & SQL retention:** `RequestTraceContext` now retains the slowest spans and slow SQL patterns rather than dropping slow items that occur after the first 32 spans or 64 unique queries.
- **Package-boundary matching fix:** Fixed `@Service` package matching so `com.example.shop` no longer matches `com.example.shopping`.
- **Backend & frontend modularity:** Refactored `TraceboardController` (1,239 lines -> ~200 lines) into focused service, parser, and tail-reader classes; split the single `index.html` into pure 7-bit ASCII HTML, CSS, and native ES-module JS files (zero npm build step) served from an allowlisted `/assets/**` endpoint.
- **Balanced log row & inspector drawer layout:** Right-aligned latency, SQL, N+1, and stack badges in log rows; moved `Request ID` to a clean borderless mono link; expanded the inspector drawer HTTP URI to full width; fixed dark-mode stack-trace text and table borders.
- **Accurate documentation wording:** Tightened `"zero-overhead"` wording to `"low-overhead"` with explicit sampled-stats documentation.

## [v0.1.1] - 2026-12-27

### Fixed
- Use dedicated `X-Traceboard-Token` header (with `Authorization: Bearer` fallback) so host apps with global JWT filters never clash with Traceboard authentication.

## [v0.1.0] - 2026-12-27

### Added
- Initial release of `traceboard-spring-boot-starter` with zero Jackson dependency, auto-configured rolling JSON file appender, bounded slow-request SQL/`@Service` tracer, recent & `.gz` archive search, isolated HMAC-SHA256 authentication, and embedded light-mode UI.

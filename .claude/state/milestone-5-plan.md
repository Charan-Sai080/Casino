# Milestone 5: Detailed Plan & Granular Scope
**Phase:** Observability, Rate Limiting & Production Readiness

## Introduction
Milestones 1–4 built the distributed core of CasinoCore: anonymous Redis sessions, pessimistic PostgreSQL ledger, Provably Fair Dice, WebSocket STOMP Blackjack, and RabbitMQ Outbox/Workers.

Milestone 5 wraps the platform in **production-grade observability, traffic protection, and operational tooling** (`milestones.md`, `requirements.md`, `lessons/observability.md`):
1. **Distributed Rate Limiting (Redis)** protecting gameplay & wallet endpoints from abuse and bot floods.
2. **Correlation IDs (`X-Correlation-ID`) & Structured MDC Logging** so every request's logs are traceable end-to-end.
3. **Prometheus Metrics & Grafana Artifacts** exposing RED metrics (Rate, Errors, Duration) plus domain gauges (`casino_ws_active_connections`, `casino_outbox_pending`, `casino_dlq_events_total`) in standard Prometheus exposition format.
4. **Secured Admin Operations API & Dashboard UI** (`/api/admin/*` + `/admin.html`) for live health, metrics, DLQ inspection, and Outbox recovery.
5. **Final Concurrency & Readiness Test Suite** verifying zero double-spends under parallel contention.

---

## 🎯 Scope & Technical Strategy
- **Offline-Safe & Zero External Bloat:** Built cleanly with Spring Boot `3.3.4` + JDK 17/27 + `StringRedisTemplate` + SLF4J `MDC` (no uncached external Maven dependencies required), while outputting 100% standard **Prometheus text format (`text/plain; version=0.0.4`)**, **Prometheus scrape config (`monitoring/prometheus.yml`)**, and **Grafana dashboard JSON (`monitoring/grafana-dashboard.json`)**.

---

## 📋 Granular Milestones

### Milestone 5.1: Correlation IDs, Structured MDC Logging & Metrics Registry
- **Goal:** Instrument every HTTP request and game resolution with traceable request IDs and Prometheus metrics.
- **Tasks**:
  1. `CorrelationIdFilter` (`OncePerRequestFilter`): reads or generates `X-Correlation-ID`, binds `correlationId` (and `accountId` when present) into SLF4J `MDC`, sets response header, and cleans up in `finally`.
  2. `logback-spring.xml`: structured log pattern outputting `timestamp`, `level`, `correlationId`, `accountId`, `logger`, and `message`.
  3. `CasinoMetricsRegistry` (`@Service`) + `MetricsFilter` (`OncePerRequestFilter`): tracks HTTP RED metrics (by method/path/status + latency), gameplay bets/wins/volume by `GameType`, rate-limit rejections, WebSocket active connections, Outbox counts, and DLQ counts; exposes `GET /api/metrics/prometheus` (`text/plain; version=0.0.4; charset=utf-8`).

### Milestone 5.2: Distributed Redis Rate Limiting (`RateLimitFilter`)
- **Goal:** Protect mutation & gameplay endpoints from flooding without breaking availability if Redis goes down.
- **Tasks**:
  1. `RedisRateLimiterService`: atomic Redis counter (`INCR` + `EXPIRE` window) keyed by `ratelimit:{tier}:{identity}:{window}` (using `account_id` when authenticated, client IP fallback otherwise).
  2. `RateLimitFilter` (`OncePerRequestFilter`): tiered limits (stricter on `POST /api/wallet/**` and `POST /api/games/**`, higher on reads; skips static/metrics/health), returns `429 Too Many Requests` with `Retry-After` and `X-RateLimit-*` headers, and fails open (`WARN` log) in Degraded Mode if Redis is unavailable.

### Milestone 5.3: Admin Operations API, Monitoring Config & Dashboard UI
- **Goal:** Provide operational visibility and recovery controls for SREs and recruiters.
- **Tasks**:
  1. `AdminDashboardController` (`/api/admin/*`) protected by `X-Admin-Key` header (`casino.admin.api-key`, constant-time `MessageDigest.isEqual` check returning `401` on missing/invalid key):
     - `GET /api/admin/overview`: component health checks (DB/Redis), active WS sessions, Outbox counts (`PENDING`/`SENT`/`FAILED`), DLQ count, and game/wallet metrics.
     - `POST /api/admin/outbox/retry-failed`: resets `FAILED` outbox rows to `PENDING` for operational recovery.
  2. `monitoring/prometheus.yml` & `monitoring/grafana-dashboard.json` (plus optional `prometheus`/`grafana` profiles in `docker-compose.yml` or documented scrape setup).
  3. `src/main/resources/static/admin.html`: clean, self-contained Admin Dashboard UI displaying live metrics, Outbox/DLQ tables, and one-click retry.

### Milestone 5.4: Final Concurrency, Integration & Readiness Verification
- **Goal:** Prove concurrency safety and full-stack readiness.
- **Tasks**:
  1. Multithreaded concurrency tests (`ExecutorService` + `CountDownLatch`) verifying `WalletService` / `DiceGameEngine` / `BlackjackGameEngine` prevent double-spends and duplicate nonce consumption under parallel load.
  2. Full test verification (`mvn clean test`) + holistic Milestone 5 Reviewer audit + final `README.md` / `walkthrough.md` polish.

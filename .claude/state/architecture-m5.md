# Milestone 5: Architecture & Production Readiness
**Scope:** Correlation ID Tracing, Prometheus RED Metrics, Redis Distributed Rate Limiting, Secured Admin Operations & Concurrency Contention Verification

---

## 1. Architectural Vision: Filter Pipeline & Observability Seam

```text
  HTTP Request
       │
       ▼  [1. CorrelationIdFilter]  (Order: HIGHEST_PRECEDENCE + 10)
       │     Reads/generates X-Correlation-ID, binds MDC(correlationId, accountId), clears in finally
       ▼  [2. MetricsFilter]        (Order: HIGHEST_PRECEDENCE + 20)
       │     Measures duration, normalizes UUID paths -> /{id}, records HTTP RED metrics (incl. 429s)
       ▼  [3. RateLimitFilter]      (Order: HIGHEST_PRECEDENCE + 30)
       │     Redis atomic window counter by tier (GAMEPLAY_WRITE / ADMIN / STANDARD), fail-open on Redis outage
       ▼
  Controllers (Session, Wallet, Fairness, Dice, Blackjack, Stats, Leaderboard, Audit, Metrics, Admin)
```

### Package & File Map
1. **`com.casino.core.observability`**
   - `CorrelationIdFilter` (`OncePerRequestFilter`, `Ordered`)
   - `CasinoMetricsRegistry` (`@Service`), `MetricsFilter` (`OncePerRequestFilter`, `Ordered`), `MetricsController` (`GET /api/metrics/prometheus`)
   - `RateLimitTier` (`GAMEPLAY_WRITE`, `ADMIN`, `STANDARD`), `RateLimitDecision`, `RedisRateLimiterService` (`@Service`), `RateLimitFilter` (`OncePerRequestFilter`, `Ordered`)
2. **`com.casino.core.admin`**
   - `AdminAuthHelper` / constant-time `X-Admin-Key` verification (`MessageDigest.isEqual`)
   - `AdminOverviewResponse` (`dbUp`, `redisUp`, `onlineAccounts`, `activeWsConnections`, `outboxPending`, `outboxSent`, `outboxFailed`, `dlqCount`, `totalAccounts`, `totalHttpRequests`, `totalRateLimitRejections`, `timestamp`)
   - `AdminDashboardController` (`GET /api/admin/overview`, `GET /api/admin/dlq`, `POST /api/admin/outbox/retry-failed`)
3. **Configuration, Static UI & Monitoring Artifacts**
   - `src/main/resources/logback-spring.xml` (structured log format with `%X{correlationId:-none}` and `%X{accountId:-anon}`)
   - `src/main/resources/static/admin.html` (self-contained Admin Dashboard UI)
   - `monitoring/prometheus.yml` & `monitoring/grafana-dashboard.json`

---

## 2. Correlation IDs & Structured MDC Logging
- **Header:** `X-Correlation-ID` (fallback `X-Request-ID`, else `UUID.randomUUID()`). Truncated/validated to safe printable ASCII `<= 64` chars to prevent log injection (`\r`/`\n` stripped).
- **MDC Keys:**
  - `correlationId`: always populated for request duration, echoed on `X-Correlation-ID` response header.
  - `accountId`: populated from `HttpSession.getAttribute("account_id")` (if valid UUID) or `"anon"`.
- **Leak Prevention:** `try { filterChain.doFilter(...); } finally { MDC.remove("correlationId"); MDC.remove("accountId"); }`.

---

## 3. Prometheus RED Metrics (`CasinoMetricsRegistry` & `MetricsController`)

### Cardinality-Safe Route Normalization
Dynamic UUID path segments (e.g., `/api/games/blackjack/rounds/550e8400-e29b-41d4-a716-446655440000/actions`) MUST be normalized to `/api/games/blackjack/rounds/{id}/actions` so Prometheus time series never grow unboundedly with round IDs.

### Exposed Prometheus Metrics (`GET /api/metrics/prometheus`, `text/plain; version=0.0.4; charset=utf-8`)
- `casino_http_requests_total{method,uri,status}` (Counter)
- `casino_http_request_duration_seconds_sum{method,uri}` & `_count{method,uri}` (Duration tracking)
- `casino_bets_total{game,outcome}` & `casino_bet_volume_total{game}` (Domain counters wired into `DiceGameEngine` & `BlackjackGameEngine`)
- `casino_rate_limit_rejected_total{tier}` (Counter)
- `casino_ws_online_accounts` (Gauge from `WebSocketPresenceService.getOnlineAccountCount()`)
- `casino_outbox_events{status}` (Gauge from `OutboxEventRepository.countByStatus(...)` for `PENDING`, `SENT`, `FAILED`)
- `casino_dlq_events_total` (Gauge from `DeadLetterEventRepository.count()`)

---

## 4. Distributed Redis Rate Limiting (`RedisRateLimiterService` + `RateLimitFilter`)

### Window Algorithm & Keying
- **Fixed-Window Atomic Counter:**
  - `windowSeconds = 60`
  - `bucket = Instant.now().getEpochSecond() / windowSeconds`
  - `key = "ratelimit:" + tier.name() + ":" + identity + ":" + bucket`
  - `count = redisTemplate.opsForValue().increment(key)`:
    - If `count == 1`, set `redisTemplate.expire(key, Duration.ofSeconds(windowSeconds + 5))`.
    - Allowed iff `count <= tier.maxRequestsPerWindow()`.
- **Tiers:**
  - `GAMEPLAY_WRITE` (`POST /api/wallet/**`, `POST /api/games/**`): `30` req / `60s`
  - `ADMIN` (`/api/admin/**`): `60` req / `60s`
  - `STANDARD` (all other `/api/**` except `/api/metrics/**`): `120` req / `60s`
- **Bypassed Paths:** `/api/metrics/**`, `/admin.html`, `/ws/**`, non-API static assets.
- **Response Headers:** `X-RateLimit-Limit`, `X-RateLimit-Remaining`; on rejection, `429 Too Many Requests` + `Retry-After` + increments `casino_rate_limit_rejected_total`.
- **Degraded Mode:** Any `RuntimeException` from Redis logs `WARN` and **fails open** (`allowed = true`) so a Redis outage never takes down gameplay.
- **Test Compatibility:** Configurable via `casino.rate-limit.enabled=true` (can be toggled cleanly in isolated controller tests if needed, while dedicated `RateLimitFilterTest` verifies `429` + fail-open).

---

## 5. Secured Admin Operations (`AdminDashboardController`)

- **Authentication:** Requires `X-Admin-Key` matching `@Value("${casino.admin.api-key:casinocore-admin-dev}")` using constant-time `MessageDigest.isEqual` on UTF-8 bytes (rejects blank configured keys or mismatched headers with `401 Unauthorized`).
- **Endpoints:**
  1. `GET /api/admin/overview` — Probes DB (`accountRepository.count()`), Redis (`connection.ping()`), WS presence, Outbox `countByStatus(...)`, DLQ count, and metrics totals.
  2. `GET /api/admin/dlq?page=0&size=20` — Paginated `DeadLetterEventDto` inspection (`page >= 0`, `1 <= size <= 100`).
  3. `POST /api/admin/outbox/retry-failed` — Resets `OutboxStatus.FAILED` rows back to `PENDING` (`attempts = 0`, `nextAttemptAt = Instant.now()`, `lastError = null`) and invokes `outboxRelayService.relayPendingEvents()`, returning `{ "requeued": N, "relayed": M }`.

---

## 6. Repository Extensions Needed
- `OutboxEventRepository`: `long countByStatus(OutboxStatus status);` and `List<OutboxEvent> findByStatus(OutboxStatus status);`
- Update `TestStubConfig` in `CasinoCoreApplicationTests`, `WebSocketStompIntegrationTest`, and `EventPipelineIntegrationTest` cleanly for any new repository methods / service dependencies.

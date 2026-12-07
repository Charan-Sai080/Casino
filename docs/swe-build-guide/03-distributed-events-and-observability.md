# Chapter 3: Transactional Outbox, RabbitMQ Workers, Redis & Observability

Now that your games work synchronously, you need **async event processing** (stats, leaderboards, audit logs) and **production hardening** (rate limiting, metrics, correlation IDs) without slowing down bet latency.

---

## 1. The Dual-Write Problem & Transactional Outbox (`event/`)

### What Happens If You Publish to RabbitMQ Inside `placeBet()`?
Suppose your `placeBet()` method does:
1. `walletRepo.save(account)` (commits to PostgreSQL)
2. `rabbitTemplate.convertAndSend(...)` (network call to RabbitMQ)

Two fatal bugs can happen:
- **Bug A:** Postgres commits, then RabbitMQ is temporarily down -> the bet succeeded, **but stats/leaderboard/audit lost the event forever**.
- **Bug B:** You publish to RabbitMQ *before* Postgres commits, then Postgres rolls back -> **workers record a phantom win that never happened!**

### The SWE Solution: Transactional Outbox (`OutboxEvent.java`, `OutboxRelayService.java`)
1. Inside the **exact same `@Transactional`** database transaction as the bet/round settlement, `DomainEventPublisher.java` saves an `OutboxEvent` row (`status = PENDING`, `payloadJson`) in PostgreSQL.
2. Because both the bet and the `OutboxEvent` live in the same Postgres database, **either both commit or both roll back**.
3. `OutboxRelayService.java` polls pending `OutboxEvent` rows (or reacts to `OutboxCreatedEvent` after commit) and publishes them to RabbitMQ, marking them `SENT` (with retry/backoff on failure).

---

## 2. RabbitMQ Topic Exchange & Idempotent Workers (`event/worker/`)

`RabbitEventConfig.java` declares a topic exchange (`casino.events`) routing `game.resolved.*` messages to **three independent queues**:
1. **`StatsRabbitListener` -> `StatsWorkerService`**: Updates `PlayerStats` (`totalBets`, `totalWins`, `totalWagered`, `totalPayout`, `netProfit`, `biggestPayout`) exposed at `GET /api/stats/me`.
2. **`LeaderboardRabbitListener` -> `LeaderboardWorkerService`**: Updates Redis sorted sets (`ZADD` / `ZINCRBY` for `NET_PROFIT` and `WAGERED`) exposed at `GET /api/leaderboard`.
3. **`AuditRabbitListener` -> `AuditWorkerService`**: Appends immutable `AuditLog` records exposed at `GET /api/audit/events`.

### Idempotent Consumers (`IdempotentEventExecutor.java`, `ProcessedEvent.java`)
Message brokers guarantee **at-least-once delivery** (a worker might receive the same message twice after a restart).
- Every worker wraps its work in `IdempotentEventExecutor`: before updating `PlayerStats`, it inserts `(eventId, consumerGroup)` into `processed_events` (unique constraint). If it already exists, it safely skips the duplicate!

### Dead-Letter Queue (`DeadLetterRabbitListener.java`, `DeadLetterEvent.java`)
If a message fails processing repeatedly (poison message), RabbitMQ routes it to a **DLQ**, where `DeadLetterRabbitListener` persists it to `dead_letter_events` so admins can inspect/replay it (`AdminDashboardController.java`) instead of crashing the consumer.

---

## 3. Protection & Observability (`observability/`)

In production, you need to protect your API from abuse and see what is happening without guessing:

1. **`CorrelationIdFilter.java` (`OncePerRequestFilter`):**
   Reads or generates `X-Correlation-Id` on every request and puts it in SLF4J `MDC` (`logback-spring.xml`) so all logs for one request share a traceable ID.
2. **`RateLimitFilter.java` + `RedisRateLimiterService.java`:**
   Uses Redis to enforce per-session/IP rate limits (`RateLimitTier`) and returns `429 Too Many Requests` with JSON `{"error": "..."}` when exceeded.
3. **`MetricsFilter.java` + `CasinoMetricsRegistry.java` + `MetricsController.java`:**
   Tracks HTTP latencies, bet counts, and active WebSocket connections via Micrometer/Prometheus (`/actuator/prometheus` & `monitoring/`).
4. **`GlobalExceptionHandler.java` (`@RestControllerAdvice`):**
   Maps domain exceptions (`InsufficientFundsException`, `IllegalArgumentException`, `IllegalStateException`) to clean `400` / `409` responses instead of leaking Java stack traces.

---

## 4. Deterministic Verification (Don't Guess — Test!)

Look at the two CLI scripts in `scripts/` to see how SWEs verify contracts and live behavior deterministically:
- **`./scripts/inspect-contract.sh`**: Generates `docs/api-contract.generated.json` & `.md` directly from the compiled controllers/DTOs (`22` HTTP endpoints, `2` STOMP handlers, `3` filters, `30` schemas).
- **`./scripts/run-live-simulation.sh`**: Runs an automated end-to-end user simulation against live Docker Postgres, Redis, RabbitMQ, and Spring Boot (`51` deterministic assertions covering sessions, wallet, dice, blackjack, fairness, stats, leaderboard, and audit).

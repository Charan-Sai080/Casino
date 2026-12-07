# Milestone 4: Architecture & Distributed Event Processing (RabbitMQ)
**Scope:** Reusable Transactional Outbox + RabbitMQ Topic Fan-Out + Idempotent Workers (Stats, Leaderboard, Audit) + DLQ & Bounded Retries

---

## 1. Architectural Vision: Decoupled, At-Least-Once Event Pipeline

Milestone 4 decouples hot gameplay (`DiceGameEngine`, `BlackjackGameEngine`) from downstream analytics, leaderboards, and compliance auditing using a **Transactional Outbox + RabbitMQ Topic Exchange** architecture (`requirements.md` §30–§35):

```text
  [DiceGameEngine / BlackjackGameEngine] (@Transactional)
       │  1. Settle Wallet + Save Round + Insert OutboxEvent (PENDING) — single ACID commit
       ▼
  [PostgreSQL: outbox_events]
       │  2. AFTER_COMMIT fast trigger + @Scheduled SKIP LOCKED fallback relay
       ▼
  [OutboxRelayService] ──▶ [RabbitMQ: casino.events.exchange (TopicExchange)]
                                 routingKey: "game.resolved.{gameType}"
                                  │
           ┌──────────────────────┼──────────────────────┐
           ▼                      ▼                      ▼
  [casino.stats.queue]   [casino.leaderboard.q]  [casino.audit.queue]
           │                      │                      │
           ▼                      ▼                      ▼
  StatsWorkerService     LeaderboardWorkerSvc    AuditWorkerService
  (IdempotentConsumer)   (IdempotentConsumer)    (IdempotentConsumer)
  -> PostgreSQL Stats    -> Redis ZSET (+DB)     -> audit_logs table
           │                      │                      │
    (after 3 exponential retries) ▼                      │
           └──────────────▶ [casino.dlx.exchange] ───────┘
                                  │
                                  ▼
                    [casino.*.dlq] -> DeadLetterMonitor -> dead_letter_events
```

### Package & Module Map (`com.casino.core.event`)
1. **`com.casino.core.event`** *(Reusable Event & Outbox Core)*
   - `GameResolvedPayload`, `GameResolvedEvent`: Versioned (`v1`) domain event envelope (`eventId`, `eventType`, `aggregateId`, `timestamp`, `version`, `payload`).
   - `OutboxStatus` (`PENDING`, `SENT`, `FAILED`), `OutboxEvent` (`outbox_events` table), `OutboxEventRepository` (with native/JPQL `SKIP LOCKED` batch claim).
   - `DomainEventPublisher`: Writes `OutboxEvent` inside the active game transaction and fires an internal Spring `OutboxCreatedEvent` for immediate post-commit dispatch.
   - `OutboxRelayService` & `OutboxSchedulingConfig`: Relays `PENDING` outbox rows to RabbitMQ (`AFTER_COMMIT` + scheduled poll fallback), marking rows `SENT` or scheduling exponential backoff retries up to `maxAttempts` (`FAILED`).
   - `RabbitEventConfig`: Declares `casino.events.exchange`, `casino.dlx.exchange`, the 3 worker queues with DLQ arguments, the 3 `.dlq` queues, Jackson JSON converter, and bounded exponential-backoff retry interceptor.
2. **`com.casino.core.event.worker`** *(Shared Idempotency & Worker Adapters)*
   - `ProcessedEvent` (`processed_events` table with `UNIQUE(consumer_group, event_id)`), `ProcessedEventRepository`, and `IdempotentEventExecutor` (shared at-least-once deduplication helper).
   - `AuditLog`, `AuditLogRepository`, `AuditWorkerService`, `AuditRabbitListener`, `AuditController`.
   - `PlayerStats`, `PlayerStatsRepository`, `StatsWorkerService`, `StatsRabbitListener`, `StatsController`.
   - `LeaderboardWorkerService`, `LeaderboardQueryService`, `LeaderboardRabbitListener`, `LeaderboardController`.
   - `DeadLetterEvent`, `DeadLetterEventRepository`, `DeadLetterService`, `DeadLetterRabbitListener`.

---

## 2. Event Contracts (`GameResolvedEvent` — `requirements.md` §33)

```json
{
  "eventId": "uuid",
  "eventType": "GameResolved",
  "aggregateId": "round-uuid",
  "timestamp": "2026-12-07T07:10:00Z",
  "version": 1,
  "payload": {
    "roundId": "round-uuid",
    "accountId": "account-uuid",
    "gameType": "BLACKJACK",
    "betAmount": 100.0000,
    "payout": 250.0000,
    "netProfit": 150.0000,
    "won": true,
    "outcome": "PLAYER_BLACKJACK",
    "settledAt": "2026-12-07T07:10:00Z"
  }
}
```
- **Routing Keys:** `game.resolved.dice`, `game.resolved.blackjack` (future: `game.resolved.roulette`, `game.resolved.baccarat`).
- **Emission Points:**
  - `DiceGameEngine.play(...)`: Emits once per resolved bet right before transaction ends.
  - `BlackjackGameEngine`: Emits **only** when `round.getState() == BlackjackState.COMPLETED` (either on immediate natural Blackjack/Push in `startRound` or on round resolution in `performAction`), using `totalBet` (`initialBet` or `2 * initialBet` if doubled) and `netProfit = payout.subtract(totalBet)`.

---

## 3. Transactional Outbox & Reliable Publishing

### Why Outbox Instead of Direct `rabbitTemplate.convertAndSend`?
1. **Atomicity:** `DiceBet`/`BlackjackRound`, `WalletTransaction`, and `OutboxEvent` commit together in PostgreSQL. If `InsufficientFundsException` rolls back the bet, the `OutboxEvent` rolls back too.
2. **Broker Outage Resilience:** If RabbitMQ is momentarily unreachable, `DiceController`/`BlackjackController` still return `200 OK` immediately after DB commit; `OutboxRelayService` retries the `PENDING` row cleanly via its scheduled sweep.
3. **Multi-Pod Safety:** `OutboxEventRepository.findDuePendingBatchForUpdate` uses PostgreSQL `SELECT ... FOR UPDATE SKIP LOCKED` so concurrent application instances never relay the same row simultaneously.
4. **No `TaskScheduler` Bean Clash:** `OutboxSchedulingConfig` uses `@EnableScheduling` + `SchedulingConfigurer` (building a dedicated local `ScheduledExecutorService` `"outbox-relay-"`) so it never collides with `webSocketHeartbeatScheduler` (`ThreadPoolTaskScheduler`) in `WebSocketConfig`! And it is gated by `@ConditionalOnProperty(name = "casino.events.outbox.scheduler-enabled", havingValue = "true", matchIfMissing = true)`.

---

## 4. RabbitMQ Topology, Retries & Dead Letter Queues (DLQ)

### Exchanges & Queues (`RabbitEventConfig`)
- **Primary Exchange:** `casino.events.exchange` (`TopicExchange`, durable)
- **Dead Letter Exchange:** `casino.dlx.exchange` (`DirectExchange`, durable)
- **Worker Queues (bound with `game.resolved.#`):**
  - `casino.stats.queue` $\rightarrow$ DLQ args: `x-dead-letter-exchange = casino.dlx.exchange`, `x-dead-letter-routing-key = casino.stats.dlq`
  - `casino.leaderboard.queue` $\rightarrow$ DLQ args: `x-dead-letter-exchange = casino.dlx.exchange`, `x-dead-letter-routing-key = casino.leaderboard.dlq`
  - `casino.audit.queue` $\rightarrow$ DLQ args: `x-dead-letter-exchange = casino.dlx.exchange`, `x-dead-letter-routing-key = casino.audit.dlq`
- **Dead Letter Queues (bound to `casino.dlx.exchange`):**
  - `casino.stats.dlq`, `casino.leaderboard.dlq`, `casino.audit.dlq`

### Bounded Retry Policy (`requirements.md` §34–§35)
- Configure `SimpleRabbitListenerContainerFactory` with Spring AMQP's `RetryInterceptorBuilder.stateless()`:
  - `maxAttempts = 3`
  - Exponential backoff: `initialInterval = 500ms`, `multiplier = 2.0`, `maxInterval = 5000ms`
  - Recoverer: `RejectAndDontRequeueRecoverer` (rejects with `requeue = false` after retries exhaust, letting RabbitMQ route the message cleanly to `casino.*.dlq` with original death headers!).
- **Graceful Broker-Absent Boot:** All `@RabbitListener` adapters and `RabbitEventConfig` are cleanly separated from pure `@Service` workers (`StatsWorkerService`, `LeaderboardWorkerService`, `AuditWorkerService`) and gated cleanly when RabbitMQ auto-config is excluded in tests (`@ConditionalOnBean(ConnectionFactory.class)` / `@ConditionalOnProperty(name = "casino.events.rabbitmq.enabled", havingValue = "true", matchIfMissing = true)`).

---

## 5. Idempotent Consumers & Worker Read Models

### Shared `IdempotentEventExecutor` (`processed_events`)
```text
Worker receives GameResolvedEvent
   ├─ 1. Quick check: existsByConsumerGroupAndEventId(group, eventId) -> if true, return cleanly
   ├─ 2. Transaction (@Transactional):
   │      - Re-check exists -> if true, return
   │      - Insert ProcessedEvent(group, eventId, eventType)
   │      - Execute worker business mutation
   │      - Commit (if worker throws, BOTH ProcessedEvent & mutation roll back!)
   └─ 3. Outer catch DataIntegrityViolationException:
          - If existsByConsumerGroupAndEventId(group, eventId) is now true -> concurrent duplicate already committed -> return cleanly (no DLQ!)
          - Otherwise rethrow so retry/DLQ handles real constraint errors.
```

### Database Tables (`PostgreSQL`)
1. **`outbox_events`:** `id` (`UUID` PK), `event_id` (`UUID`, `UNIQUE`), `event_type` (`VARCHAR(64)`), `aggregate_id` (`UUID`), `routing_key` (`VARCHAR(128)`), `payload_json` (`TEXT`), `version` (`INT`), `status` (`PENDING` / `SENT` / `FAILED`), `attempts` (`INT`), `next_attempt_at` (`TIMESTAMPTZ`), `last_error` (`VARCHAR(512)`), `created_at` (`TIMESTAMPTZ`), `published_at` (`TIMESTAMPTZ`). Index on `(status, next_attempt_at, created_at)`.
2. **`processed_events`:** `id` (`UUID` PK), `consumer_group` (`VARCHAR(64)`), `event_id` (`UUID`), `event_type` (`VARCHAR(64)`), `processed_at` (`TIMESTAMPTZ`). Unique constraint `uq_processed_events_group_event` on `(consumer_group, event_id)`.
3. **`player_stats`:** `id` (`UUID` PK), `account_id` (`UUID`), `game_type` (`VARCHAR(32)`), `total_bets` (`BIGINT`), `total_wins` (`BIGINT`), `total_wagered` (`NUMERIC(19,4)`), `total_payout` (`NUMERIC(19,4)`), `net_profit` (`NUMERIC(19,4)`), `biggest_payout` (`NUMERIC(19,4)`), `last_played_at` (`TIMESTAMPTZ`), `version` (`@Version`). Unique `uq_player_stats_account_game` on `(account_id, game_type)`.
4. **`audit_logs`:** `id` (`UUID` PK), `event_id` (`UUID`, `UNIQUE`), `event_type` (`VARCHAR(64)`), `aggregate_id` (`UUID`), `account_id` (`UUID`), `game_type` (`VARCHAR(32)`), `payload_json` (`TEXT`), `occurred_at` (`TIMESTAMPTZ`), `recorded_at` (`TIMESTAMPTZ`). Index on `(account_id, occurred_at DESC)`.
5. **`dead_letter_events`:** `id` (`UUID` PK), `original_queue` (`VARCHAR(128)`), `routing_key` (`VARCHAR(128)`), `payload` (`TEXT`), `error_message` (`VARCHAR(1024)`), `received_at` (`TIMESTAMPTZ`). Index on `(received_at DESC)`.

### Redis Sorted Set Leaderboard (`LeaderboardWorkerService` + `LeaderboardQueryService`)
- Redis keys:
  - `leaderboard:net_profit` (`ZINCRBY` by `netProfit`)
  - `leaderboard:wagered` (`ZINCRBY` by `betAmount`)
- **Degraded Mode:** Redis errors log a warning without failing the worker (so stats/DB remain accurate); `GET /api/leaderboard` reads from Redis Sorted Sets first and falls back to aggregated `player_stats` queries in PostgreSQL if Redis is down or empty!

---

## 6. REST Read APIs
1. **`GET /api/stats/me`** (`StatsController`, session-scoped `401` if unauthenticated):
   - Returns overall aggregated totals + list of per-`GameType` `PlayerStatsDto`.
2. **`GET /api/leaderboard?metric=NET_PROFIT&limit=10`** (`LeaderboardController`, public read, `1 <= limit <= 100`):
   - Returns ranked entries (`rank`, `accountId`, `score`) from Redis ZSET or PostgreSQL fallback.
3. **`GET /api/audit/events?page=0&size=20`** (`AuditController`, session-scoped `401` if unauthenticated):
   - Returns paginated `AuditLogDto` scoped strictly to the caller's `accountId`.
4. **`GET /api/audit/dlq?page=0&size=20`** (`AuditController`, session-scoped `401` if unauthenticated):
   - Returns paginated `DeadLetterEventDto` for operational/admin inspection.

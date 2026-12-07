# Milestone 4: Detailed Plan & Granular Scope
**Phase:** Distributed Event Processing & Asynchronous Workers (RabbitMQ)

## Introduction
Right now, `DiceGameEngine` and `BlackjackGameEngine` synchronously deduct bets, generate provably fair outcomes, credit winnings, and record game history. As CasinoCore scales, secondary workloads — **player statistics aggregation, real-time leaderboards, and compliance audit logs** — must NOT block the hot gameplay loop or roll back a settled bet if an analytics table is temporarily slow.

Milestone 4 introduces an **Event-Driven Architecture (EDA)** powered by **RabbitMQ** (already provisioned in `docker-compose.yml` and `pom.xml` via `spring-boot-starter-amqp`), implementing:
1. A reusable **`GameResolvedEvent`** envelope (`eventId`, `eventType`, `aggregateId`, `timestamp`, `version`, `payload`).
2. **Post-Commit / Outbox-Safe Event Publishing** so uncommitted or rolled-back bets never emit phantom events, and broker hiccups never fail gameplay.
3. **Fan-out Exchange + Independent Worker Queues** (Stats, Leaderboard, Audit) implementing `requirements.md` §30–§35.
4. **At-Least-Once Idempotent Consumers** (`processed_events` deduplication per `(consumerGroup, eventId)`).
5. **Bounded Exponential-Backoff Retries & Dead Letter Queues (DLQ)** to isolate poison-pill messages cleanly.

---

## 🎯 Scope & Classification
- **Classification:** Distributed Asynchronous Messaging & Worker Pipeline
- **Reusability Goal:**
  - `GameResolvedEvent` and `DomainEventPublisher` are 100% game-agnostic (`GameType` enum) — emitting uniformly from **Dice**, **Blackjack**, and any future game (**Roulette**, **Baccarat**).
  - `IdempotentEventConsumerSupport` / `ProcessedEvent` deduplication is shared across all workers (`stats-worker`, `leaderboard-worker`, `audit-worker`), so future workers (e.g., VIP loyalty, fraud detection) plug in with minimal boilerplate.

---

## ❓ Scope Check / Recommended Defaults
1. **Milestone 4 Core Scope:** Focus M4 on the **Distributed Event Pipeline** (`GameResolvedEvent` + RabbitMQ `TopicExchange` fan-out + Stats, Leaderboard & Audit workers + DLQ & Retries + Query APIs), matching [milestones.md](file:///Users/charancherry/dev/ccWorkSpace/Casino/milestones/milestones.md#L21-L26) — while keeping extra games (Roulette / Baccarat) for after M5 or as a fast add-on using our reusable `GameEngine`, `ProvablyFairService`, and `ProvablyFairDeckService`.
2. **Event Delivery Reliability:** Use **Spring `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)` + Outbox fallback / durable `outbox_events` table** (or confirm whether you want the full Transactional Outbox pattern in M4 — Outbox guarantees zero lost events even if the app crashes right after DB commit before RabbitMQ ACKs!).

---

## 📋 Granular Milestones

### Milestone 4.1: Event Contracts, Outbox & RabbitMQ Topology (`com.casino.core.event`)
- **Goal:** Define versioned domain event envelopes, RabbitMQ Topic Exchange / Queues / DLQs, and safe post-commit publishing.
- **Tasks**:
  1. Create `DomainEvent` / `GameResolvedEvent` (`eventId`, `eventType`, `aggregateId`, `timestamp`, `version`, `GameResolvedPayload`: `roundId`, `accountId`, `gameType`, `betAmount`, `payout`, `netProfit`, `won`, `outcome`).
  2. Configure RabbitMQ topology (`RabbitEventConfig`):
     - `casino.events.exchange` (`TopicExchange`, durable) & `casino.dlx.exchange` (`DirectExchange`, durable).
     - Worker queues (`casino.stats.queue`, `casino.leaderboard.queue`, `casino.audit.queue`) bound to `game.resolved.*`, each configured with `x-dead-letter-exchange` + `x-dead-letter-routing-key` pointing to its corresponding `.dlq` (`casino.stats.dlq`, `casino.leaderboard.dlq`, `casino.audit.dlq`).
     - Bounded retry advice/factory (`maxAttempts`, exponential backoff + jitter) and Jackson JSON message converter.
  3. Create `DomainEventPublisher` (and `OutboxEvent` / transactional publishing seam) + wire `DiceGameEngine` and `BlackjackGameEngine` (on `COMPLETED` rounds) to emit `GameResolvedEvent`.

### Milestone 4.2: Idempotent Consumer Framework & Audit Worker (`com.casino.core.event.worker`)
- **Goal:** Guarantee at-least-once idempotent processing across all workers and build the Audit Log worker.
- **Tasks**:
  1. Create `ProcessedEvent` entity (`processed_events` table with composite unique constraint `(consumer_group, event_id)`) and `IdempotentConsumerGuard` (reusable helper ensuring duplicate redeliveries short-circuit cleanly without re-applying mutations).
  2. Create `AuditLog` entity (`audit_logs` table) and `AuditWorker` consuming `casino.audit.queue`.
  3. Create DLQ handler/inspector (`DeadLetterRecord` / `DeadLetterMonitor`) capturing failed messages routed to `.dlq` queues for inspection.

### Milestone 4.3: Player Statistics & Leaderboard Workers
- **Goal:** Build asynchronous read-model projections for player analytics and global rankings.
- **Tasks**:
  1. **Stats Worker:** Create `PlayerStats` entity (`player_stats` table per `(account_id, game_type)` or account aggregate: `totalBets`, `totalWins`, `totalWagered`, `totalPayout`, `netProfit`, `biggestPayout`, `lastPlayedAt`) and `StatsWorker` consuming `casino.stats.queue`.
  2. **Leaderboard Worker:** `LeaderboardWorker` consuming `casino.leaderboard.queue` updating Redis Sorted Sets (`leaderboard:net_profit`, `leaderboard:wagered`) with defensive degraded-mode handling if Redis is offline.

### Milestone 4.4: Read APIs, End-to-End Tests & Resilience Verification
- **Goal:** Expose query endpoints for stats, leaderboards, and audit inspection, plus full retry/DLQ/idempotency tests.
- **Tasks**:
  1. `StatsController` (`/api/stats/me`), `LeaderboardController` (`/api/leaderboard?metric=net_profit&limit=10`), and `AuditController` (`/api/audit/events` / `/api/audit/dlq` for diagnostics).
  2. Comprehensive unit & integration tests verifying duplicate delivery idempotency, exponential-backoff DLQ routing on fatal errors, and `Dice` / `Blackjack` event emission (`mvn clean test`).

# CasinoCore: Distributed Backend Simulation

Welcome to **CasinoCore**, a production-grade, distributed backend engineering showcase built with **Spring Boot 3.3.4**.

> **Disclaimer**: This is a pure technology simulation project. It uses **virtual credits only**. There is no real-money gambling, no payment processing, and no conversion of virtual credits into monetary value. It is designed strictly to demonstrate advanced backend engineering patterns.

## Project Vision
CasinoCore is a virtual multiplayer casino backend designed to highlight high-concurrency transaction management, real-time state synchronization, and event-driven architecture.

The core philosophy of this project is: **Simple for the user, sophisticated underneath.** Users receive an anonymous, persistent identity immediately upon connecting, completely removing friction while the backend seamlessly manages distributed state, append-only ledgers, and cryptographically provable fairness.

## Architecture & Tech Stack
* **Language / Framework**: Java 17 & Spring Boot 3.3.4 (Web, Data JPA, Validation, Cache, AMQP, WebSocket STOMP)
* **Primary Database**: PostgreSQL (Source of truth, append-only ledger wallets, `PESSIMISTIC_WRITE` row locking, JPA / Hibernate `ddl-auto=update`)
* **In-Memory Store**: Redis (Session persistence, `@Cacheable` balance caching, `SETNX` idempotency, fixed-window rate limiting (`INCR` + `EXPIRE`))
* **Message Broker**: RabbitMQ (Transactional Outbox relay, topic exchange, idempotent consumer workers, Dead-Letter Queue)
* **Real-Time Communication**: STOMP over WebSockets (`/ws`) with session-authenticated handshakes and presence tracking
* **Observability & Ops**: `CasinoMetricsRegistry` / `MetricsController` Prometheus metrics (`/api/metrics/prometheus`), Grafana dashboards (`monitoring/`), correlation-ID MDC logging, and `/admin.html`
* **Infrastructure**: Docker & Docker Compose

## Completed Milestones (1–5)

### Milestone 1: Core Ledger & Session Foundation
* **Ledger-Based Wallets**: Append-only `WalletTransaction` ledger (`DEPOSIT`, `WITHDRAWAL`, `BET`, `WIN`, `REFUND`) with `BigDecimal` 4-decimal precision (`HALF_EVEN`).
* **Pessimistic Concurrency Control**: `PESSIMISTIC_WRITE` row-level locking via `findByIdForUpdate` prevents double-spending under concurrent load.
* **Anonymous Sessions**: Frictionless anonymous session creation and lookup backed by PostgreSQL and Redis.

### Milestone 2: Provably Fair Gaming & Real-Time WebSockets
* **Cryptographic Fairness (`SeedService`, `ProvablyFairService`)**: Commit-reveal scheme using `HMAC-SHA256` with `(serverSeed, clientSeed, nonce)` and atomic nonce consumption.
* **Provably Fair Dice (`DiceGameEngine`)**: `UNDER` / `OVER` roll derivation (`0.00`–`99.99`) with 1.00% house edge (`99.00%` RTP) and immutable bet history.
* **Provably Fair Blackjack (`BlackjackGameEngine`)**: Fisher-Yates shuffled 52-card deck (`ProvablyFairDeckService`), server-authoritative state machine (`PLAYER_TURN` -> `COMPLETED`), S17 dealer rules, 3:2 natural Blackjack payouts, `HIT` / `STAND` / `DOUBLE_DOWN` actions, and global lock ordering (`Account` -> `GameSeed` -> `BlackjackRound`).
* **STOMP WebSockets**: Real-time game state updates, user-targeted queues, and active connection presence tracking (`WebSocketPresenceService`).

### Milestone 3: Redis Caching, Idempotency & Rate Limiting
* **Balance Caching**: `@Cacheable` / `@CacheEvict` on `WalletService` balances.
* **Idempotency**: `SETNX`-backed idempotency protection and action replay guards on financial and game endpoints.
* **Distributed Rate Limiting**: `RedisRateLimiterService` and `RateLimitFilter` protecting API endpoints from burst abuse.

### Milestone 4: Event-Driven Architecture (Transactional Outbox + RabbitMQ)
* **Transactional Outbox (`DomainEventPublisher`, `OutboxRelayService`)**: Game resolution events are persisted atomically in PostgreSQL within the game transaction and reliably relayed to RabbitMQ.
* **Idempotent Consumer Workers**: Decoupled `AuditWorkerService`, `StatsWorkerService`, and `LeaderboardWorkerService` using `IdempotentEventExecutor` to guarantee at-most-once side effects.
* **Dead-Letter Queue (DLQ)**: Failed messages are routed to dead-letter storage (`DeadLetterService`) for inspection and replay.

### Milestone 5: Observability, Admin Dashboard & Concurrency Verification
* **Metrics & Monitoring**: `CasinoMetricsRegistry`, `MetricsFilter`, `CorrelationIdFilter`, and Prometheus/Grafana configurations in `monitoring/`.
* **Admin Dashboard (`/admin.html`)**: Protected by `X-Admin-Key`, surfacing live DB/Redis health, WebSocket presence, outbox counts, HTTP/rate-limit metrics, paginated DLQ inspection, and failed outbox retry controls.
* **Concurrency Contention Suite (`ConcurrencyContentionTest`)**: Multithreaded JUnit 5 contention tests verifying double-spend prevention, distinct nonce allocation without `(seed_id, nonce)` collisions, and exclusive Blackjack `startRound` / `STAND` state transitions.

## Getting Started (Local Development)

### 1. Start the Infrastructure
Start PostgreSQL (`5432`), Redis (`6379`), and RabbitMQ (`5672` / `15672`):
```bash
docker compose up -d
```

### 2. Run the Application
```bash
./mvnw spring-boot:run
```
Once running:
* **Admin Dashboard**: `http://localhost:8080/admin.html`
* **Prometheus Metrics**: `http://localhost:8080/api/metrics/prometheus`

### 3. Run the Test Suite
Run the full unit, integration, and multithreaded contention test suite:
```bash
mvn clean test
```
Verified test suite: **199 tests run, 0 failures, 0 errors, 0 skipped**.

# CasinoCore System Design: Distributed Architecture & High-Performance Engineering

> **A Production-Grade, Staff-Level Architectural Guide to Building Resilient, Real-Time, Financially Incorruptible Gaming Systems.**

---

## Executive Architecture Summary

Online casinos represent one of the most hostile engineering environments in modern computing. The system must process thousands of financial operations per second, guarantee **absolute financial consistency** (zero double-spends, zero floating-point discrepancies, zero phantom balances), maintain **sub-50ms round-trip latency** to preserve player immersion, synchronize **multiplayer table states** across distributed server clusters, and provide **cryptographic proof of fairness** to eliminate any suspicion of algorithmic rigging.

This system design book series breaks down the complete architecture of **CasinoCore**, demonstrating how modern distributed primitives—PostgreSQL, Redis, Apache Kafka, WebSockets, and CSPRNG cryptographic engines—interlock into an incorruptible, fault-tolerant platform.

```
                                    ┌────────────────────────┐
                                    │     Client Layer       │
                                    │ (React / Vue / Mobile) │
                                    └───────────┬────────────┘
                                                │
                                    HTTPS / WSS │ TLS 1.3 Termination
                                                ▼
                                    ┌────────────────────────┐
                                    │   Edge Ingress Layer   │
                                    │  (Cloudflare / Envoy)  │
                                    └───────────┬────────────┘
                                                │
                             ┌──────────────────┴──────────────────┐
                             ▼                                     ▼
                  ┌──────────────────────┐              ┌──────────────────────┐
                  │ HTTP Rest Gateway    │              │ WebSocket Gateway    │
                  │ (Spring Cloud / K8s) │              │ (Netty / Spring WS)  │
                  └──────────┬───────────┘              └──────────┬───────────┘
                             │                                     │
                             └──────────────────┬──────────────────┘
                                                │
                                                ▼
                                ┌───────────────────────────────┐
                                │   Core Application Cluster    │
                                │  (CasinoCore Pod 1...Pod N)   │
                                └───────┬───────┬───────┬───────┘
                                        │       │       │
              ┌─────────────────────────┘       │       └─────────────────────────┐
              ▼                                 ▼                                 ▼
   ┌─────────────────────┐           ┌─────────────────────┐           ┌─────────────────────┐
   │ In-Memory Tier      │           │ Persistence Tier    │           │ Asynchronous Tier   │
   │ (Redis Sentinel)    │           │ (PostgreSQL Primary)│           │ (Kafka Cluster)     │
   ├─────────────────────┤           ├─────────────────────┤           ├─────────────────────┤
   │ - Distributed Locks │           │ - Double-Entry Ledger│          │ - Game Events Topic │
   │ - Session Store     │           │ - Row-Level Locks   │           │ - Audit & Analytics │
   │ - Table State Cache │           │ - ACID Transactions │           │ - Leaderboard Sync  │
   │ - Pub/Sub Backplane │           │ - Read Replicas     │           │ - VIP / XP Stream   │
   └─────────────────────┘           └─────────────────────┘           └─────────────────────┘
```

---

## Core System Invariants & Non-Negotiable Axioms

Every architectural decision in CasinoCore is governed by five non-negotiable axioms:

1. **Conservation of Balance ($\sum \Delta \text{Assets} = \sum \Delta \text{Liabilities}$)**: 
   Money cannot be created or destroyed out of thin air. Every credit to a user wallet must be strictly balanced by an equal debit from the house vault within an immutable, double-entry financial ledger.
2. **Deterministic Idempotency ($f(f(x)) = f(x)$)**: 
   Network failures are inevitable. A client retrying an HTTP request or an at-least-once message queue redelivery must *never* result in a duplicate spin, duplicate debit, or duplicate payout.
3. **Sub-50ms Perception-to-PDU Latency**: 
   A player pressing "Spin" or "Hit" must receive visual confirmation within 50ms (p99). Heavy side-effects (leaderboards, loyalty points, analytics, anti-fraud evaluation) must be decoupled from the synchronous execution path.
4. **Server-Authoritative State Synchronization**: 
   The client is an untrusted rendering terminal. All game state, RNG calculations, card dealing, and win evaluations occur strictly on the backend. Distributed multiplayer tables must synchronize with zero drift across multiple pods.
5. **Provable Cryptographic Fairness**: 
   The house cannot tamper with outcomes after a bet is made, and the player cannot predict outcomes before placing a bet. Outcomes are cryptographically bound via HMAC-SHA256 commit-reveal protocols verifiable by any third party.

---

## Global Latency Budget Allocation (Target: < 50ms p99)

In online gaming, latency equals bounce rate. Below is the strict latency budget allocated across the CasinoCore infrastructure stack for a synchronous `/api/v1/games/slots/spin` request:

| Processing Phase | Subsystem / Mechanism | Budget Target | Implementation Details |
| :--- | :--- | :--- | :--- |
| **Ingress & TLS** | Edge Gateway (Envoy / CDN) | $8.0\text{ ms}$ | HTTP/2 or HTTP/3 multiplexing, TLS 1.3 zero-RTT resumption |
| **Authentication & Session** | Spring Security + Redis Filter | $1.5\text{ ms}$ | In-memory Redis token lookup / HMAC cookie signature verification |
| **Idempotency Check** | Redis Distributed Lock | $1.2\text{ ms}$ | `SET lock:bet:{id} NX PX 5000` via single-roundtrip pipeline |
| **Fairness / RNG Derivation**| Cryptographic PRNG Engine | $0.3\text{ ms}$ | In-memory `HMAC-SHA256` hashing (CSPRNG seed buffer) |
| **Core Ledger Transaction** | PostgreSQL Primary | $12.0\text{ ms}$ | `SELECT FOR UPDATE` on account row + `INSERT INTO journal_entry` |
| **Event Emission** | Transactional Outbox / Kafka | $1.0\text{ ms}$ | Batch insert into local outbox table (same DB TX) or async fire |
| **Response Serialization** | Jackson JSON / Netty Buffer | $0.8\text{ ms}$ | Direct byte-buffer writing without reflection overhead |
| **Network Egress (Transit)** | Public Internet / Fiber Backhaul | $20.0\text{ ms}$ | Average edge-to-client mobile/fiber ping |
| **Total Round-Trip (p99)** | **End-to-End Budget** | **$\le 44.8\text{ ms}$**| **Well within 50ms zero-friction target** |

---

## The 5 Core System Design Modules

This curriculum is organized into five deep-dive architectural chapters. Each chapter addresses a critical distributed systems challenge, provides full blueprints, inspects exact technology mechanics, handles catastrophic failure modes, and equips you with interview defense strategies.

```
lessons/sys-design/
├── README.md                                    # (You are here) Master Overview & Architecture Map
├── double-spend-and-financial-integrity.md      # Chapter 1: Distributed Concurrency & Financial Ledgers
├── high-throughput-subsecond-gameplay.md        # Chapter 2: Fast-Path CQRS & Asynchronous Event Pipelines
├── distributed-multiplayer-table-sync.md        # Chapter 3: WebSocket Topologies & Real-Time State Backplanes
├── frictionless-anonymous-identity.md           # Chapter 4: Ephemeral Identity & Lazy Account Hydration
└── provable-fairness-and-cryptographic-trust.md # Chapter 5: Commit-Reveal Protocols & Cryptographic PRNG
```

---

### [Chapter 1: Double-Spend Prevention & Financial Integrity](double-spend-and-financial-integrity.md)
* **The Problem**: High-frequency click spamming, concurrent API exploitation, network retries causing double-debits, race conditions resulting in negative account balances, and floating-point rounding errors.
* **The Solution**: 4-layer defense-in-depth:
  1. Client-generated `Idempotency-Key` (UUIDv4) with 24-hour payload caching.
  2. Redis Distributed Locking (`SET NX PX` / Redlock) for rapid deduplication.
  3. PostgreSQL pessimistic row-level locking (`SELECT ... FOR UPDATE`).
  4. Immutable double-entry bookkeeping ledger (`journal_entries` and `postings`) with database `CHECK (balance >= 0)` constraints.
* **Key Technologies**: PostgreSQL MVCC, Write-Ahead Logging (WAL), Redis atomic primitives, Spring Boot `@Transactional`.

---

### [Chapter 2: High-Throughput Sub-Second Gameplay](high-throughput-subsecond-gameplay.md)
* **The Problem**: Synchronous execution of secondary side-effects (global leaderboards, VIP progression, analytics, AML audit trails, affiliate tracking) adds hundreds of milliseconds of latency, degrading gameplay.
* **The Solution**: Command Query Responsibility Segregation (CQRS) + Transactional Outbox Pattern:
  1. **Synchronous Fast Path (<15ms)**: Validate bet, execute RNG spin, commit balance delta, return outcome.
  2. **Asynchronous Slow Path (Decoupled)**: Write event to Outbox table, stream via Kafka to worker pools.
  3. Real-time global leaderboards powered by Redis Sorted Sets (`ZADD`, `ZREVRANGE`).
* **Key Technologies**: Apache Kafka, PostgreSQL Outbox Pattern, Debezium CDC, Redis Sorted Sets, HikariCP pool tuning.

---

### [Chapter 3: Distributed Multiplayer Table Synchronization](distributed-multiplayer-table-sync.md)
* **The Problem**: Real-time multiplayer games (Blackjack, Live Roulette, Crash) where players are connected to different application pods across a Kubernetes cluster. State desynchronization, countdown timer drift, and race conditions during simultaneous betting windows.
* **The Solution**: Server-Authoritative State Engine + Distributed Pub/Sub Backplane:
  1. WebSocket RFC 6455 persistent connections terminated at edge gateway.
  2. Redis Pub/Sub table channels (`table:{id}:events`) broadcasting game phase transitions to all pods.
  3. Single-pod table leasing via Redlock to ensure single-writer authority per table round.
  4. Monotonic event sequence numbers (`seq_id`) enabling reconnecting clients to catch up without re-syncing entire table state.
* **Key Technologies**: WebSockets, TCP Framing, Netty EventLoop, Redis Pub/Sub, Redis Streams (`XADD`/`XRANGE`).

---

### [Chapter 4: Frictionless Anonymous Identity & Session Lifecycle](frictionless-anonymous-identity.md)
* **The Problem**: Mandatory upfront registration leads to a 70%+ user drop-off. However, anonymous users still require isolated wallets, rate limiting, anti-abuse protection, and a frictionless path to permanent account upgrade without balance loss.
* **The Solution**: Ephemeral Identity with Lazy Materialization & Cryptographic Sessions:
  1. Instantaneous guest account provisioning with CSPRNG UUID.
  2. Cryptographically signed, tamper-proof `HttpOnly; SameSite=Strict` session tokens.
  3. In-memory Redis session caching backed by lazy PostgreSQL row materialization.
  4. Atomic two-phase account upgrade and balance migration workflow when anonymous players register or sign in via OAuth.
* **Key Technologies**: Cryptographic Session Signatures (HMAC-SHA256), Redis Hash storage, Spring Security SecurityFilterChain, Atomic Ledger Migration.

---

### [Chapter 5: Provable Fairness & Cryptographic Trust](provable-fairness-and-cryptographic-trust.md)
* **The Problem**: Skeptical players suspecting server-side manipulation ("the game is rigged against me") during statistical losing streaks, damaging platform retention.
* **The Solution**: Cryptographic Commit-Reveal Scheme:
  1. **Pre-Commitment**: Server generates CSPRNG `server_seed`, hashes it (`SHA-256`), and sends hash to the client *before* the round begins.
  2. **Entropy Injection**: Client injects their own random entropy (`client_seed`) and an incrementing `nonce`.
  3. **Outcome Derivation**: Backend executes `HMAC-SHA256(server_seed, client_seed:nonce)` and maps the hex digest to game outcomes via uniform byte slicing.
  4. **Post-Game Verification**: Player rotates seed, reveals the raw `server_seed`, and verifies on an independent client-side calculator.
* **Key Technologies**: Java `SecureRandom` (`/dev/urandom`), HMAC-SHA256, Commit-Reveal Protocols, WebCrypto API, IEEE-754 floating-point normalization.

---

## Global Cross-Cutting Technology Matrix

| System Capability | Primary Technology | Secondary / Fallback | Critical Metric / SLI |
| :--- | :--- | :--- | :--- |
| **Financial Ledger** | PostgreSQL 16 (ACID, MVCC) | Write-Ahead Log (WAL) Archives | $0.00$ ledger discrepancy |
| **Distributed Locking** | Redis (Lua Redlock script) | Database Row Pessimistic Lock | Lock acquire $< 2\text{ ms}$ |
| **Hot Session Cache** | Redis 7 Cluster | PostgreSQL Read Replica | Cache hit ratio $> 99.8\%$ |
| **Event Streaming** | Apache Kafka | PostgreSQL Transactional Outbox | Message publish $< 3\text{ ms}$ |
| **Real-Time Tables** | WebSockets (RFC 6455) | Server-Sent Events (SSE) Fallback | Heartbeat jitter $< 10\text{ ms}$ |
| **Leaderboards** | Redis Sorted Sets (`ZSET`) | ClickHouse / Batch Materialized Views | Rank query $< 1\text{ ms}$ |
| **Fairness Generation**| Java `SecureRandom` + HMAC | WebCrypto API (Client verifier) | PRNG entropy $256\text{ bits}$ |

---

## How to Study This Series

1. **For System Design Interviews (Staff / Principal Level)**:
   - Study Section 1 for requirements gathering, clarifying questions, and SLA framing.
   - Memorize the architectural diagrams in Section 2.
   - Master Section 3's deep-dive technology mechanics to explain *why* PostgreSQL's `SELECT FOR UPDATE` or Redis Lua scripts prevent race conditions better than naive locks.
   - Leverage Section 5 ("System Design Interview Guide") for crisp trade-off arguments and battle-tested answers to interviewer follow-ups.
2. **For Production Engineering & Implementation**:
   - Inspect the concrete SQL schemas, Java Spring Boot snippets, and Lua scripts in Section 3.
   - Implement the self-healing and fault-recovery patterns documented in Section 4.
   - Verify your database connection pool settings and Redis timeout configurations against the production-tuned parameters provided throughout the chapters.

# High-Throughput Sub-Second Gameplay Architecture

> **Decoupling Fast-Path Financial Core from Heavy Asynchronous Side-Effects using CQRS, Kafka, and Redis Sorted Sets.**

---

## 1. Problem Statement & User Experience Objectives

### 1.1 The User-Facing Failure Modes in Naive Synchronous Designs
In a naive monolithic casino backend, processing a single slot spin or roulette bet triggers an avalanche of synchronous tasks within a single HTTP request thread:

```
[ POST /api/v1/spin ]
   ├── 1. Deduct Bet from Wallet (DB Write)              -> 15ms
   ├── 2. Calculate RNG Outcome (CPU Math)              -> 1ms
   ├── 3. Credit Winnings if Won (DB Write)             -> 15ms
   ├── 4. Update Global Daily Leaderboard (DB Query)    -> 120ms (Table Locks!)
   ├── 5. Recalculate Player VIP Tier & XP (DB Read/Upd)-> 45ms
   ├── 6. Evaluate AML / Anti-Fraud Risk Rules          -> 80ms
   ├── 7. Emit Push Notification to Player's Friends    -> 150ms (External Network)
   └── 8. Write Audit Trail to Analytics Warehouse       -> 60ms
   ─────────────────────────────────────────────────────────────
   TOTAL SYNCHRONOUS LATENCY: ~486ms!
```

#### What Goes Wrong for the Player:
1. **The Choppy Reel Spin (Jank & UI Freezing)**: Slot machines and instant games rely on sensory immersion. The reels spin in 60fps WebGL/Canvas. If the HTTP response takes 500ms+ due to a slow analytics query, the animation stutters, the reels hang awkwardly, and the illusion of a smooth physical machine is shattered.
2. **Cascading Failure & Connection Exhaustion**: If the external push notification service or the analytics warehouse encounters latency, application server threads remain blocked. Tomcat/Netty thread pools saturate, HikariCP database connection pools deplete, and the entire platform collapses under a global `HTTP 503 Service Unavailable`.
3. **The "Poison Pill" Failure**: If updating a player's VIP tier fails due to a transient database deadlock or null pointer exception, the entire database transaction rolls back. The player's legitimate slot spin is aborted, their balance deduction is rolled back, and an error is displayed—even though the core bet and RNG generation succeeded perfectly!

### 1.2 User Experience (UX) Objectives
* **Strict Sub-50ms Round-Trip Response (p99)**: The synchronous path must execute exclusively what is required to determine the round outcome and update the player's balance.
* **Non-Blocking Auxiliary Progression**: Level-up animations, VIP tier upgrades, leaderboard badges, and promotional rewards must update asynchronously. They appear in the player's HUD within 500ms–1000ms without stalling subsequent spins.
* **Zero Lost Events**: Every single spin event must reliably reach analytics, fraud detection, and regulatory audit archives with guaranteed at-least-once delivery.

### 1.3 Scale Considerations
* **Throughput**: 10,000 active concurrent players generating 3,000 spins/second.
* **Leaderboard Density**: Millions of active scores continuously shifting in real-time.
* **Spike Ingestion**: High-frequency promotional events (e.g., "$100,000 Weekend Tournament") generating massive 10x traffic bursts.

---

## 2. Architectural Blueprint & Component Interaction

To decouple the critical game loop from auxiliary systems, CasinoCore adopts **Command Query Responsibility Segregation (CQRS)** combined with the **Transactional Outbox Pattern** and **Apache Kafka streaming**.

### 2.1 Dual-Path Architectural Blueprint

```
                      [ Client / Mobile App / WebGL ]
                                     │
                      1. POST /spin  │  Sub-50ms Response
                      (Idempotency)  │  { outcome: "WIN", payout: 50.00 }
                                     ▼
                ┌─────────────────────────────────────────┐
                │   Core Game Service (Fast Path / Sync)  │
                ├─────────────────────────────────────────┤
                │ - Verify Idempotency in Redis           │
                │ - RNG Generation (HMAC-SHA256)          │
                │ - Wallet Transaction (Postgres ACID)    │
                │ - Write Event to DB 'outbox' Table      │
                └────────────────────┬────────────────────┘
                                     │
                         Single ACID │ Commit (WAL)
                                     ▼
                        ┌────────────────────────┐
                        │   PostgreSQL Primary   │
                        ├────────────────────────┤
                        │ - accounts (Balance)   │
                        │ - journal_entries      │
                        │ - outbox (GameEvent)   │
                        └────────────┬───────────┘
                                     │
                   Debezium CDC /    │ Polling Publisher
                   Transaction Tail  ▼
                        ┌────────────────────────┐
                        │   Kafka Ingestion Bus  │
                        │   Topic: 'game-events' │
                        └────────────┬───────────┘
                                     │
         ┌───────────────────────────┼───────────────────────────┐
         │ Partition Key: account_id │                           │
         ▼                           ▼                           ▼
┌──────────────────┐       ┌──────────────────┐        ┌──────────────────┐
│ Leaderboard Svc  │       │ VIP & Loyalty Svc│        │ Fraud & AML Svc  │
├──────────────────┤       ├──────────────────┤        ├──────────────────┤
│ - Redis ZADD     │       │ - Recalculate XP │        │ - Risk Scoring   │
│ - Redis ZREVRANGE│       │ - Tier Upgrade   │        │ - Anomaly Detect │
│ (Sub-millisecond)│       │ - Push Alert     │        │ - FinCEN Flags   │
└──────────────────┘       └──────────────────┘        └──────────────────┘
```

### 2.2 Step-by-Step Lifecycle of the Request

#### Phase 1: The Synchronous Fast Path (< 15ms Execution)
1. **Request Ingress**: Client submits `POST /api/v1/games/slots/spin` with bet amount and `Idempotency-Key`.
2. **Deterministic RNG**: Backend computes the outcome in memory using CSPRNG seeds ($< 0.5\text{ ms}$).
3. **Atomic Persistence**: Inside a single PostgreSQL transaction:
   - Deduct bet and credit winnings on the `accounts` row.
   - Insert an immutable record into `journal_entries`.
   - Insert an event payload into the `outbox` table (`event_type = 'GAME_ROUND_RESOLVED'`).
4. **Commit & Return**: Database transaction commits. HTTP 200 is immediately returned to the client. The client starts reel stop animations instantly.

#### Phase 2: The Asynchronous Event Pipeline (Decoupled)
5. **Outbox Extraction**: A Change Data Capture (CDC) connector (Debezium) or high-throughput batch worker tails the PostgreSQL Write-Ahead Log (WAL) and publishes the event to Apache Kafka topic `game-events`.
6. **Parallel Downstream Processing**:
   - **Leaderboard Consumer**: Parses the win amount and updates Redis Sorted Sets (`ZADD leaderboard:daily`) in $< 1\text{ ms}$.
   - **Loyalty Consumer**: Calculates VIP tier points and updates the user profile asynchronously.
   - **Fraud/AML Consumer**: Runs behavioral velocity heuristics in isolation without touching the core game database.

---

## 3. Deep-Dive Technology Mechanics (How Tech X Solves Problem Y)

### 3.1 The Transactional Outbox Pattern

A fundamental mistake in distributed architectures is **dual writing**:
```java
// ANTI-PATTERN: Dual Writing Causes Phantom Discrepancies
@Transactional
public void executeSpin(...) {
    accountRepository.updateBalance(...); // Success!
    kafkaTemplate.send("game-events", event); // What if Kafka broker is unreachable?
    // If Kafka throws exception, DB rolls back, but what if DB commits and Kafka fails?
}
```
If the database commits but the network blip drops the Kafka send, the event is permanently lost. If Kafka succeeds but the database transaction rolls back due to a deadlock, an event was published for a game round that never existed!

#### The Outbox Solution
By writing the event to an `outbox` table *inside the exact same local database transaction* as the balance deduction, atomicity is guaranteed by PostgreSQL's ACID properties:

```sql
CREATE TABLE outbox (
    id BIGSERIAL PRIMARY KEY,
    aggregate_type VARCHAR(64) NOT NULL, -- e.g., 'GAME_ROUND'
    aggregate_id VARCHAR(64) NOT NULL,   -- e.g., 'rnd_88291'
    event_type VARCHAR(64) NOT NULL,     -- 'ROUND_COMPLETED'
    payload JSONB NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT NOW(),
    processed BOOLEAN NOT NULL DEFAULT FALSE
);

CREATE INDEX idx_outbox_unprocessed ON outbox(id) WHERE processed = FALSE;
```

---

### 3.2 Real-Time Leaderboards via Redis Sorted Sets (`ZSET`)

Relational databases cannot maintain real-time leaderboards for millions of active users. A query like:
```sql
-- SLOW: Scans millions of rows, creates table contention
SELECT user_id, SUM(payout) as total_win,
       RANK() OVER (ORDER BY SUM(payout) DESC) as player_rank
FROM game_rounds
WHERE created_at >= NOW() - INTERVAL '24 HOURS'
GROUP BY user_id;
```
This query takes seconds to run, locking rows and thrashing CPU caches.

#### Why Redis Sorted Sets are the Perfect Primitive
Redis `ZSET` stores unique members mapped to a 64-bit floating point `score`. Internally, Redis represents Sorted Sets using a dual data structure:
1. A **Hash Table** mapping member $\to$ score (enabling $O(1)$ score lookups).
2. A **Skip List** with probabilistic multi-level forward pointers (enabling $O(\log N)$ rank insertions and $O(\log N + M)$ range queries).

```
Level 3:  [Head] ─────────────────────────────► [User 101: 5000] ──► NIL
Level 2:  [Head] ──────────► [User 45: 2500] ──► [User 101: 5000] ──► NIL
Level 1:  [Head] ─► [U2: 500] ─► [User 45: 2500] ─► [User 101: 5000] ──► NIL
```

#### Production Leaderboard Operations
1. **Update Player Win Score**:
   ```redis
   -- Add or increment score atomically
   ZINCRBY leaderboard:daily:2026-10-15 150.00 "user:9021"
   ```
2. **Fetch Top 10 High Rollers (with Scores)**:
   ```redis
   -- Fetches elements from rank 0 to 9 in descending order (O(log N + M))
   ZREVRANGE leaderboard:daily:2026-10-15 0 9 WITHSCORES
   ```
3. **Fetch Specific Player's Exact Rank**:
   ```redis
   -- Zero-indexed rank in descending order (O(log N))
   ZREVRANK leaderboard:daily:2026-10-15 "user:9021"
   ```

---

### 3.3 Apache Kafka Ingestion & Partitioning Mechanics

To ensure downstream consumers process events correctly, Kafka topic partitioning must be strictly designed around domain boundaries.

#### Why `account_id` Must Be the Partition Key
Kafka guarantees message order **only within a single partition**. If two events for the same player (`SPIN_1` followed by `SPIN_2`) are routed to different partitions, Consumer Thread A and Consumer Thread B could execute them out of order, corrupting sequential VIP status or running turnover counters.

By setting the Kafka message key to `account_id.toString()`, Kafka's Murmur2 partitioner hashes the key:
$$\text{Partition} = \text{murmur2}(\text{account\_id}) \pmod{\text{Total Partitions}}$$
All events for a specific user are guaranteed to land on the exact same partition, processed strictly in sequential order.

#### Spring Boot Kafka Producer Configuration
```java
package com.casino.core.config;

import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.serializer.JsonSerializer;

import java.util.HashMap;
import java.util.Map;

@Configuration
public class KafkaProducerConfig {

    @Bean
    public ProducerFactory<String, Object> producerFactory() {
        Map<String, Object> configProps = new HashMap<>();
        configProps.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, "localhost:9092");
        configProps.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        configProps.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JsonSerializer.class);
        
        // Resilience settings for financial streaming
        configProps.put(ProducerConfig.ACKS_CONFIG, "all"); // Wait for in-sync replicas
        configProps.put(ProducerConfig.RETRIES_CONFIG, 10);
        configProps.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true); // Prevents broker-level duplicates
        configProps.put(ProducerConfig.COMPRESSION_TYPE_CONFIG, "snappy");
        configProps.put(ProducerConfig.LINGER_MS_CONFIG, 5); // Micro-batching for ultra throughput
        
        return new DefaultKafkaProducerFactory<>(configProps);
    }

    @Bean
    public KafkaTemplate<String, Object> kafkaTemplate() {
        return new KafkaTemplate<>(producerFactory());
    }
}
```

#### High-Throughput Leaderboard Consumer
```java
package com.casino.core.consumer;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Service;

import java.time.LocalDate;

@Service
public class LeaderboardEventConsumer {

    private static final Logger log = LoggerFactory.getLogger(LeaderboardEventConsumer.class);
    private final StringRedisTemplate redisTemplate;

    public LeaderboardEventConsumer(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @KafkaListener(topics = "game-events", groupId = "leaderboard-service-group", concurrency = "3")
    public void consumeGameEvent(ConsumerRecord<String, JsonNode> record, Acknowledgment ack) {
        try {
            JsonNode event = record.value();
            String eventType = event.get("eventType").asText();

            if ("ROUND_COMPLETED".equals(eventType)) {
                String userId = event.get("userId").asText();
                double winAmount = event.get("payout").asDouble();

                if (winAmount > 0) {
                    String dailyKey = "leaderboard:daily:" + LocalDate.now();
                    redisTemplate.opsForZSet().incrementScore(dailyKey, "user:" + userId, winAmount);
                }
            }

            // Manual offset acknowledgment guarantees at-least-once processing
            ack.acknowledge();
        } catch (Exception ex) {
            log.error("Failed to process leaderboard event from offset {}", record.offset(), ex);
            // Do not ack; Kafka will redeliver or route to Dead-Letter Queue
            throw ex;
        }
    }
}
```

---

## 4. Edge Cases, Failure Modes & Self-Healing

### 4.1 Downstream Consumer Lag Spikes
* **The Failure**: During a $500,000 jackpot drop, 50,000 players spin simultaneously. The Kafka `game-events` topic receives 5,000 events/second. The VIP calculation worker does complex SQL computations and begins lagging behind by 100,000 offsets.
* **The Impact**: Core gameplay is **completely unaffected**! The synchronous spin endpoint continues responding in $< 30\text{ ms}$ because it does not depend on Kafka consumer progress.
* **Self-Healing & Scaling**:
  1. Horizontal Pod Autoscaler (HPA) monitors Kafka consumer group lag metric (`kafka_consumergroup_lag`).
  2. As lag exceeds 10,000, Kubernetes spins up additional consumer pods up to the total partition count (e.g., from 4 pods to 16 pods).
  3. Kafka automatically triggers a consumer group rebalance. Ingestion throughput multiplies 4x, rapidly draining the backlog.

### 4.2 The Poison Pill Message & Dead-Letter Queue (DLQ)
* **The Failure**: A corrupted JSON payload with a missing `userId` field is published to `game-events`. When the consumer attempts to parse it, a `NullPointerException` is thrown. If the consumer retries endlessly, the partition is completely blocked.
* **The Self-Healing Mechanism**:
  1. CasinoCore configures a `SeekToCurrentErrorHandler` with a `DeadLetterPublishingRecoverer`.
  2. The consumer attempts processing up to 3 times with exponential backoff (100ms, 500ms, 2000ms).
  3. If all attempts fail, Kafka automatically diverts the message to a dedicated topic: `game-events.DLQ`.
  4. The partition offset advances, normal message consumption resumes immediately, and an alert notifies the on-call engineer with the stack trace and raw payload for offline analysis.

### 4.3 Redis Node Crash & Leaderboard Volatility
* **The Failure**: The Redis primary node hosting the active daily leaderboard crashes under memory pressure.
* **The Self-Healing Mechanism**:
  1. **Persistence Snapshots**: Redis is configured with both RDB (snapshot every 60s) and AOF (`appendfsync everysec`).
  2. **Sentinel / Redis Cluster Failover**: Redis Sentinel promotes an in-sync replica to primary within 3 seconds.
  3. **Cold Recovery via ClickHouse/Postgres**: If Redis suffers total unrecoverable data loss, an automated recovery script executes a query over the PostgreSQL `journal_entries` table for the day and reconstructs the Redis Sorted Set in seconds using pipeline batches:
     ```bash
     psql -c "SELECT user_id, SUM(amount) FROM postings WHERE type='CREDIT' AND created_at >= CURRENT_DATE GROUP BY user_id;" \
       | redis-cli --pipe
     ```

---

## 5. System Design Interview Guide

### 5.1 How to Pitch and Defend This Architecture
When an interviewer asks: *"How do you design a gaming platform that serves 10,000 spins per second with sub-50ms latency while maintaining real-time global leaderboards and complex VIP tracking?"*, structure your answer around the **Fast Path vs Slow Path Dichotomy**:

1. **State the Core Principle (Separation of Concerns)**: Make it clear that you never allow secondary concerns (analytics, leaderboards, notifications) to run in the critical synchronous execution path.
2. **Defend the Transactional Outbox Pattern**: Explain why publishing directly to Kafka inside a Spring Boot `@Transactional` method is an anti-pattern (dual-write problem). Defend why saving events in a PostgreSQL `outbox` table guarantees ACID-level durability and eliminates lost events.
3. **Showcase In-Memory Data Structures**: Explain why Redis Sorted Sets (`ZSET` / Skip List) are mathematically superior to relational `GROUP BY` queries for leaderboards ($O(\log N)$ vs $O(N)$).
4. **Demonstrate Partitioning Mastery**: Proactively explain why Kafka message keys must be partitioned by `account_id` to guarantee strictly ordered sequential state updates per player.

### 5.2 Critical Engineering Trade-offs

| Architectural Decision | Alternative Considered | Why CasinoCore Chose This Approach | Trade-off Accepted |
| :--- | :--- | :--- | :--- |
| **Transactional Outbox + Kafka** | Direct Synchronous HTTP calls | Prevents external service outages from blocking core spin transactions. | Eventual consistency: Leaderboards update ~200ms after the spin commits. |
| **Redis Sorted Sets (In-Memory)** | PostgreSQL `RANK()` Queries | Relational index scans cannot sustain 5,000 score increments/sec; Redis handles 100k+/sec. | RAM consumption; leaderboards must be reconstructed if Redis loses persistence. |
| **Kafka Manual Offset Ack** | Auto-Commit Offsets (`enable.auto.commit = true`) | Auto-commit causes message loss if the worker crashes before business logic completes. | Requires custom error-handling and dead-letter queue routing code. |

### 5.3 Key Metrics & SLIs/SLOs to Defend

* **Synchronous Spin Latency (SLO: p99 < 50ms, p50 < 15ms)**: Measured from API Gateway receipt to HTTP 200 transmission.
* **Asynchronous Propagation Lag (SLO: p95 < 500ms)**: Time elapsed from PostgreSQL transaction commit to Redis leaderboard score update.
* **Outbox Drain Rate**: Monitored via `SELECT COUNT(*) FROM outbox WHERE processed = FALSE`. Backlog should remain near zero during steady-state.
* **Kafka Consumer Lag**: Monitored via Prometheus Kafka Exporter. Any partition with lag $> 5,000$ triggers auto-scaling alerts.

# Event-Driven Architecture & Message Brokers (Kafka vs. RabbitMQ)

## 1. Introduction
### What is this tool/concept?
**Event-Driven Architecture (EDA)** is a software design paradigm in which decoupled microservices communicate asynchronously by emitting, detecting, and reacting to state-change notifications called **Events** (e.g. `BetPlacedEvent`, `GameResolvedEvent`, `JackpotTriggeredEvent`). 

A **Message Broker** is specialized distributed infrastructure middleware (such as **Apache Kafka** or **RabbitMQ**) that receives, stores, routes, and delivers these events between producer services and consumer services without requiring producers to know who is listening or whether consumers are currently online.

### A simple, intuitive analogy for how it works
* **Synchronous REST / HTTP Calls**: A telephone call. The Game Engine calls the Financial Ledger service, waits while it rings, stays on the line while the ledger processes, and hangs up. If the Ledger's phone is busy or disconnected, the call drops, the Game Engine crashes or blocks, and the entire casino freezes.
* **RabbitMQ (The Smart Post Office Box)**: You drop an addressed envelope into a postal drop box. The post office sorts it into specific delivery boxes based on routing rules. When a mail carrier (worker service) picks up the letter, delivers it, and signs off, the envelope is shredded and discarded.
* **Apache Kafka (The Continuous Flight Data Recorder / Immutable Ledger)**: A high-speed, append-only magnetic tape reel. Every event that happens in the casino is written onto the tape sequentially and numbered with an incremental index (offset `0, 1, 2, ...`). The tape never erases a message when someone reads it. Ten different departments (Financial Ledger, VIP Analytics, Fraud Detection, Live WebSocket Broadcaster) can each read the tape independently at their own speed with their own tape-reading heads.

### Where does it fit in the modern tech stack?
Message brokers decouple CasinoCore's low-latency gaming engine from slow, heavy downstream processing:
* **Producer (CasinoCore Game Engine)**: Resolves a game round (e.g. Roulette or Crash), writes the immediate outcome in RAM/Redis, emits a `GameResolvedEvent` to the broker within 2 milliseconds, and immediately starts the next round.
* **Message Broker (Kafka / RabbitMQ)**: Reliably buffers and replicates the event across cluster disks.
* **Consumers (Asynchronous Workers)**:
  * *Ledger Service*: Debits house revenue, credits player accounts in PostgreSQL.
  * *VIP Tier & Loyalty Service*: Calculates player points.
  * *Anti-Money Laundering (AML) & Fraud Engine*: Evaluates suspicious betting velocity.
  * *Notification / WebSocket Service*: Pushes payout toasts to the player's UI.

```
                  ┌──► [ Financial Ledger Service ] (PostgreSQL Write)
                  │
[ Game Engine ] ──┼──► [ VIP & Quests Service ]
(Emits Event)     │
                  ├──► [ Fraud & AML Detection ]
                  │
                  └──► [ Live Stream WebSocket Broadcaster ]
```

---

## 2. Why We Use It
### What problem does this solve?
1. **Cascading Service Failures (Temporal Coupling)**: In synchronous architectures, if the analytics or fraud detection service goes down or experiences latency spikes, the game engine thread pool starves and crashes. EDA insulates the core game loop from downstream dependencies.
2. **Backpressure & Traffic Spikes**: If 10,000 players win simultaneously during a high-stakes New Year's Eve tournament, synchronous database writes would overload database connection pools. A message broker acts as a shock absorber, queuing events so workers process them at a steady, sustainable rate.
3. **Extensibility Without Code Modification**: When adding a new feature (e.g. "Send Discord Webhook on Big Win"), developers simply attach a new consumer to the existing `GameResolvedEvent` topic without touching or risking the Game Engine codebase.

### What did engineers do before this existed?
* **Synchronous HTTP/gRPC Chains**: Services chained HTTP requests (`Game -> Wallet -> Loyalty -> Analytics`). A single timeout in the chain failed the entire operation.
* **Database Polling Tables**: Systems wrote events to an `outbox` or `jobs` SQL table, and background worker threads polled the database (`SELECT * FROM jobs WHERE status = 'PENDING' FOR UPDATE LIMIT 50 SKIP LOCKED`). Under high load, polling generated severe lock contention and saturated database CPU.

### What are the primary benefits for a business or engineering team?
* **Zero Lost Events**: Durable broker persistence guarantees events survive server crashes and power loss.
* **Elastic Consumer Scalability**: Add more consumer containers during peak traffic to increase parallel processing capacity without downtime.
* **Replayability (Kafka)**: If a bug in the VIP points calculation is discovered after 3 days, engineers can rewind consumer offsets back 72 hours and reprocess historical events with the fixed code.

---

## 3. How It Works Internally
### High-level architecture: Kafka vs. RabbitMQ
| Architectural Dimension | Apache Kafka | RabbitMQ |
| :--- | :--- | :--- |
| **Primary Architecture** | Distributed Append-Only Commit Log | Smart Broker, Dumb Consumer Queue |
| **Message Consumption Model** | Pull-based (Consumers pull batches using offsets) | Push-based (Broker pushes to prefetch limit) |
| **Message Retention** | Retained on disk until TTL (e.g. 7 days), regardless of reads | Deleted from queue immediately once ACKed |
| **Ordering Guarantees** | Strictly ordered **per partition** | Strictly ordered FIFO **per queue** |
| **Throughput Capacity** | Millions of messages/sec (Sequential disk I/O) | 20k - 100k messages/sec (Memory/Erlang actor model) |
| **Complex Routing** | Basic (Topic/Key partition hashing) | Highly flexible (Direct, Topic, Fanout, Headers exchanges) |

#### Apache Kafka Internal Architecture
```
Topic: "game-resolved-events"
┌─────────────────────────────────────────────────────────────┐
│ Partition 0: [0] ──► [1] ──► [2] ──► [3] ──► [4] ...        │ ◄── Consumer A (Group 1)
├─────────────────────────────────────────────────────────────┤
│ Partition 1: [0] ──► [1] ──► [2] ──► [3] ...                │ ◄── Consumer B (Group 1)
├─────────────────────────────────────────────────────────────┤
│ Partition 2: [0] ──► [1] ──► [2] ──► [3] ──► [4] ──► [5] ...│ ◄── Consumer C (Group 1)
└─────────────────────────────────────────────────────────────┘
```
* **Topic & Partitions**: A topic is sharded into multiple partitions. Partitions are the unit of parallelism.
* **Partition Key**: When CasinoCore publishes `GameResolvedEvent`, it sets the **Partition Key** to `userId` or `gameId`. Kafka hashes the key (`MurmurHash2(key) % num_partitions`) to ensure all events for the same player land on the exact same partition, preserving strict chronological ordering!
* **Consumer Group**: Multiple consumer instances share work. Each partition is assigned to exactly one consumer within the group.

### Key concepts and vocabulary
* **Offset**: A sequential 64-bit integer assigned to each record in a Kafka partition. It acts as the record's unique ID. The consumer tracks its progress by committing its latest read offset.
* **Dead Letter Queue (DLQ)**: A separate queue or topic where messages that repeatedly fail processing (e.g. corrupted JSON or permanent database constraint violations) are routed after exhausting retry limits, preventing poison-pill messages from blocking the queue.
* **At-Least-Once Delivery**: The standard distributed messaging guarantee. The broker guarantees messages won't be lost, but network disconnects on consumer ACK may cause duplicate deliveries. (Requires consumers to be **idempotent**!).
* **Ack Modes (Kafka Producer `acks=all`)**: Producer waits for the partition leader and all in-sync replicas (ISR) to acknowledge the write before proceeding.

### Underlying OS, network, or engine mechanics it relies on
* **Sequential Disk I/O**:
  Sequential disk writes on modern NVMe drives achieve speeds of 2-3 GB/s—virtually as fast as random RAM access. Kafka avoids random disk seeks by purely appending to the end of partition segment files.
* **Linux Page Cache & `sendfile` Zero-Copy Optimization**:
  When Kafka streams messages from disk to network sockets, it bypasses JVM user memory completely using the Linux `sendfile()` system call:
```
Traditional: Disk ──► OS Page Cache ──► JVM User Memory ──► Socket Buffer ──► NIC
Kafka Zero-Copy: Disk ──► OS Page Cache ─────────────────────────────────────► NIC (Zero CPU copies!)
```
* **TCP Batching**: Kafka producers batch events in memory until either `batch.size` (e.g. 64KB) or `linger.ms` (e.g. 10ms) is reached, amortizing TCP packet overhead.

---

## 4. Real-Life Scenarios & Behaviors
### Scenario A: Local Development
* **Docker Compose (Kafka + Kraft Mode - No Zookeeper needed)**:
```yaml
services:
  kafka:
    image: confluentinc/cp-kafka:7.5.0
    container_name: casinocore-kafka
    ports:
      - "9092:9092"
    environment:
      KAFKA_NODE_ID: 1
      KAFKA_PROCESS_ROLES: 'broker,controller'
      KAFKA_LISTENERS: 'PLAINTEXT://0.0.0.0:9092,CONTROLLER://0.0.0.0:9093'
      KAFKA_ADVERTISED_LISTENERS: 'PLAINTEXT://localhost:9092'
      KAFKA_CONTROLLER_LISTENER_NAMES: 'CONTROLLER'
      KAFKA_LISTENER_SECURITY_PROTOCOL_MAP: 'CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT'
      KAFKA_CONTROLLER_QUORUM_VOTERS: '1@localhost:9093'
      KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR: 1
      CLUSTER_ID: 'MkU3OEVBNTcwNTJENDM2Qk'
```
* **Spring Boot Consumer Implementation with DLQ Retry**:
```java
@Service
@Slf4j
public class GameResolutionConsumer {

    @Autowired
    private LedgerService ledgerService;

    @RetryableTopic(
        attempts = "3",
        backoff = @Backoff(delay = 1000, multiplier = 2.0),
        dltStrategy = DltStrategy.FAIL_ON_ERROR,
        include = { TransientDatabaseException.class }
    )
    @KafkaListener(topics = "casino.game.resolved", groupId = "financial-ledger-group")
    public void processGameResolved(GameResolvedEvent event, Acknowledgment ack) {
        log.info("Processing game resolution for game: {}, user: {}", event.getGameId(), event.getUserId());
        ledgerService.applyGamePayout(event);
        ack.acknowledge(); // Manual commit after DB success
    }

    @DltHandler
    public void handleDeadLetter(GameResolvedEvent event, @Header(KafkaHeaders.EXCEPTION_MESSAGE) String error) {
        log.error("CRITICAL: Payout failed after retries for event {}. Sent to DLQ. Error: {}", event, error);
        // Alert on-call SRE via PagerDuty / Slack webhook
    }
}
```

### Scenario B: CI/CD & Testing
* **EmbeddedKafka or Testcontainers Testing**:
```java
@SpringBootTest
@EmbeddedKafka(partitions = 3, topics = { "casino.game.resolved" })
class KafkaConsumerIntegrationTest {

    @Autowired
    private KafkaTemplate<String, GameResolvedEvent> kafkaTemplate;

    @Autowired
    private LedgerRepository ledgerRepository;

    @Test
    void testGameResolutionCreditsPlayerLedger() {
        GameResolvedEvent event = new GameResolvedEvent("game-99", "user-123", new BigDecimal("250.00"));
        kafkaTemplate.send("casino.game.resolved", event.getUserId(), event);

        // Awaitility: wait until consumer writes to DB
        await().atMost(5, TimeUnit.SECONDS).untilAsserted(() -> {
            Optional<LedgerEntry> entry = ledgerRepository.findByTransactionId("game-99");
            assertTrue(entry.isPresent());
            assertEquals(new BigDecimal("250.00"), entry.get().getAmount());
        });
    }
}
```

### Scenario C: Production Scale
* **Consumer Group Partition Rebalancing**:
  If a topic has 12 partitions, and you run 4 Spring Boot consumer pods, each pod processes 3 partitions. If traffic surges, scaling to 12 pods assigns exactly 1 partition per pod. (Note: Running 13 pods means the 13th pod will sit idle, because a single partition cannot be split across multiple consumers in the same group!).
* **Consumer Lag Monitoring**:
  * **Consumer Lag** = `Current Partition Log End Offset` - `Current Consumer Committed Offset`.
  * If consumer lag increases monotonically, consumers are falling behind real-time traffic, indicating need for horizontal scaling or database query optimization.

### Scenario D: Failure & Recovery
* **Consumer Poison Pill & DLQ Recovery**:
  If an event contains malformed data or a bug triggers a `NullPointerException`, a naive consumer crashes, restarts, reads the same message, crashes again, and enters an infinite crash loop (queue head-of-line blocking).
  * *Resolution*: Spring Kafka's `DefaultErrorHandler` intercepts the exception, logs it, forwards the poisonous message to `casino.game.resolved.DLT`, commits the parent offset, and continues processing the next message without interrupting the partition.
* **Broker Partition Leader Election**:
  If Kafka Broker 1 crashes, the cluster Controller detects the ZooKeeper/KRaft heartbeat loss and immediately promotes an In-Sync Replica (ISR) on Broker 2 to be the new partition leader within milliseconds, without message loss when `min.insync.replicas=2` and `acks=all`.

---

## 5. Interview Cheat Sheet
### Top 3 questions recruiters/senior engineers ask about this topic

#### 1. When would you choose Apache Kafka over RabbitMQ for an event-driven system?
*Model Answer*:
"I would choose Apache Kafka when high-throughput log ingestion, strict chronological ordering per entity (via partition keys), long-term message retention, and event replayability are primary requirements—such as streaming millions of gaming ticks, financial event sourcing, or training analytics models where multiple consumers need to read the same stream at independent speeds. I would choose RabbitMQ when the system requires complex, flexible routing topologies (e.g. exchange bindings with topic or header wildcards), granular per-message acknowledgment, priority queues, and transient task worker queues where messages are consumed and immediately deleted."

#### 2. How do you guarantee strict message ordering in a distributed Kafka cluster?
*Model Answer*:
"Kafka only guarantees strict message ordering **within a single partition**, never across multiple partitions of a topic. To guarantee ordering for a specific entity (e.g. all transactions for a specific user or game table), the producer must assign a deterministic **Partition Key** (such as `userId` or `tableId`). Kafka hashes this key so all related events land sequentially in the same partition. Additionally, to prevent network re-ordering caused by retries, the producer must enable idempotence (`enable.idempotence=true`), which limits in-flight requests per connection to 5 while maintaining sequence numbers at the broker level."

#### 3. What is a Dead Letter Queue (DLQ), and how should you design consumer error handling and retries?
*Model Answer*:
"A Dead Letter Queue is a secondary queue or topic used to isolate messages that cannot be processed successfully after exhausting retry policies, preventing unprocessable messages from blocking the entire partition or entering infinite crash loops. Our retry strategy distinguishes between **Transient Exceptions** (network blips, database connection timeouts) and **Fatal Exceptions** (JSON serialization errors, illegal domain states). Transient errors are retried with exponential backoff and jitter. Once retry limits are exhausted, or if the error is fatal, the error handler routes the message with error headers to the DLQ, alerts engineers via monitoring, and commits the offset so the consumer can continue."

### Keywords you must mention in an interview
* **Event-Driven Architecture (EDA) & Temporal Decoupling**
* **Append-Only Commit Log vs Transient Message Queues**
* **Kafka Partitions, Offsets, and Consumer Groups**
* **Partition Key Hashing & Ordering Guarantees**
* **Zero-Copy Optimization (`sendfile` syscall & OS Page Cache)**
* **Producer `acks=all`, `min.insync.replicas`, and Idempotence**
* **Dead Letter Topic (DLT/DLQ) & Exponential Backoff Retry**
* **Consumer Lag Monitoring**

# Book 4: WebSockets, Redis & RabbitMQ — Real-Time Gameplay, Caching & Event-Driven Architecture

> **Series:** CasinoCore Exhibition Engineering Books  
> **Scope:** HTTP vs WebSockets vs STOMP, Session-Authenticated Handshakes & Hole-Card Security, Redis (`HttpSession`, Rate Limiting, `ZSET` Leaderboards), the Dual-Write Problem, Transactional Outbox, RabbitMQ Topic Exchanges, Idempotent Consumers, Dead-Letter Queues, and Real Production Bugs Solved.

---

## Chapter 1: HTTP vs WebSockets vs STOMP

### 1.1 Why HTTP Polling Breaks Real-Time Games
In a traditional HTTP request-response cycle, the client must initiate every exchange:
- **Short Polling:** The browser calls `GET /api/round` every 500 ms. 99% of responses say *"nothing changed"*, burning CPU, thread pools, and 500–2,000 bytes of HTTP headers per request.
- **Long Polling:** The server holds the request open until an event occurs, then closes it, forcing a new TCP/HTTP request cycle for every message.
- **Server-Sent Events (SSE):** A persistent one-way stream from server to client—great for read-only feeds, but the client cannot send actions back on the same channel.

**WebSockets (RFC 6455)** solve this with a single `HTTP 101 Switching Protocols` upgrade handshake. Once upgraded, the underlying TCP socket stays open for **full-duplex** communication with only 2–10 bytes of framing overhead per message.

### 1.2 Why STOMP on Top of WebSockets?
Raw WebSockets only give you untyped text or binary frames—there is no built-in concept of "topics", "user queues", or "message routing". **STOMP (Simple Text Oriented Messaging Protocol)** adds lightweight framing (`CONNECT`, `SUBSCRIBE`, `SEND`, `MESSAGE`) on top of WebSockets.

In CasinoCore's [`WebSocketConfig.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/ws/WebSocketConfig.java):

```java
@Override
public void configureMessageBroker(MessageBrokerRegistry registry) {
    registry.enableSimpleBroker("/topic", "/queue")
            .setHeartbeatValue(new long[]{10000, 10000})
            .setTaskScheduler(webSocketHeartbeatScheduler());
    registry.setApplicationDestinationPrefixes("/app");
    registry.setUserDestinationPrefix("/user");
}

@Override
public void registerStompEndpoints(StompEndpointRegistry registry) {
    String[] originPatterns = (allowedOrigins == null || allowedOrigins.length == 0)
            ? new String[]{"*"}
            : allowedOrigins;
    registry.addEndpoint("/ws/casino")
            .addInterceptors(sessionHandshakeInterceptor)
            .setHandshakeHandler(accountPrincipalHandshakeHandler)
            .setAllowedOriginPatterns(originPatterns);
}
```

Look at the exact routing paths:
- **Handshake Endpoint:** `/ws/casino` (native WebSocket—no `.withSockJS()`!)
- **Client -> Server Actions:** `/app/games/blackjack/start` and `/app/games/blackjack/action` (handled by `@MessageMapping` in [`BlackjackController.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/game/blackjack/BlackjackController.java))
- **Server -> Private User Queue:** `/user/queue/blackjack` (and `/user/queue/errors` for sanitized STOMP errors)
- **Heartbeats:** `10000 ms` incoming / `10000 ms` outgoing on a dedicated `webSocketHeartbeatScheduler` (`ws-heartbeat-1`) so idle NAT gateways and Nginx proxies don't drop the socket.

---

## Chapter 2: WebSocket Authentication & Hole-Card `"??"` Security

A common mistake is leaving WebSocket endpoints unauthenticated or trusting a `userId` field inside the STOMP JSON payload. If you trust a client-supplied `userId`, any player can subscribe to another player's `/user/queue/blackjack` or impersonate them.

### 2.1 Session-Backed Handshake (`SessionHandshakeInterceptor`)
[`SessionHandshakeInterceptor.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/ws/SessionHandshakeInterceptor.java) runs **during the HTTP Upgrade handshake**, before the WebSocket connection is established:

1. Extracts the existing `HttpSession` (`getSession(false)`)—which is backed by **Redis** (`spring-session-data-redis`).
2. Reads the `"account_id"` session attribute and parses it as a `UUID` via `SessionAccountHelper.parseAccountId(...)`.
3. If missing or invalid, rejects the upgrade with `HttpStatus.UNAUTHORIZED` (`401`) and returns `false`.
4. Otherwise, stores `attributes.put("accountId", accountId)` and returns `true`.

### 2.2 Binding the STOMP `Principal` (`AccountPrincipalHandshakeHandler`)
[`AccountPrincipalHandshakeHandler.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/ws/AccountPrincipalHandshakeHandler.java) overrides `determineUser(...)` to read `ACCOUNT_ID_ATTRIBUTE` (`"accountId"`) from the handshake `attributes` map and return a `Principal` whose `getName()` is `accountId.toString()`.

Spring's `SimpMessagingTemplate.convertAndSendToUser(accountId.toString(), "/queue/blackjack", view)` inside [`GameEventPublisher.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/ws/GameEventPublisher.java) routes the message **exclusively** to WebSocket sessions authenticated with that `Principal`.

### 2.3 Hole-Card `"??"` Masking
Even on a private `/user/queue/blackjack` channel, the player must not see the dealer's face-down hole card before the round finishes. [`BlackjackRoundView.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/game/blackjack/dto/BlackjackRoundView.java) checks `round.getState() == BlackjackState.COMPLETED`:
- While `PLAYER_TURN`: `dealerCards` is `[CardView.visible(upcard), CardView.hiddenCard()]` where `hiddenCard()` has `code = "??"`, `rank = null`, `suit = null`, `hidden = true`, and `dealerScore` only reflects `upcard`.
- Once `COMPLETED`: all dealer cards are revealed with full `CardView.visible(...)` and the true `dealerScore`.

---

## Chapter 3: Redis in CasinoCore — Sessions, Rate Limiting & Leaderboards

Redis runs an in-memory, single-threaded command execution loop backed by non-blocking OS I/O multiplexing (`epoll` / `kqueue`), delivering sub-millisecond operations across three distinct workloads in CasinoCore:

### 3.1 Distributed `HttpSession` & Idempotency Locks
- **Sessions:** Spring Session stores `account_id` in Redis so both REST controllers and `SessionHandshakeInterceptor` share the same authenticated session across horizontal pods.
- **Idempotency & Concurrency Locks:** `DiceController` and `BlackjackController` use `SET lock:... PENDING NX EX 60` to reject concurrent duplicate clicks (`409 Conflict`) and cache the serialized response under `idempotency:...` with a 24-hour TTL.

### 3.2 Distributed Rate Limiting (`RedisRateLimiterService`)
[`RedisRateLimiterService.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/observability/RedisRateLimiterService.java) implements a **fixed-window distributed rate limiter** using atomic Redis `INCR` counters (an alternative to Lua token-bucket scripts when simple per-window caps suffice):

```java
long nowSec = clock.instant().getEpochSecond();
long bucket = nowSec / tier.windowSeconds();
long retryAfter = Math.max(1L, tier.windowSeconds() - (nowSec % tier.windowSeconds()));
String key = "ratelimit:" + tier.name() + ":" + identity + ":" + bucket;

Long count = redisTemplate.opsForValue().increment(key);
if (count == 1L) {
    redisTemplate.expire(key, Duration.ofSeconds(tier.windowSeconds() + KEY_TTL_GRACE_SECONDS));
}
```

Crucially, `RedisRateLimiterService` **fails open**: if Redis throws a `RuntimeException`, it logs a warning and returns `allowed = true` so a cache outage never blocks legitimate gameplay.

### 3.3 Real-Time `ZSET` Leaderboards (`LeaderboardWorkerService`)
Computing a "Top Players by Net Profit" leaderboard in SQL (`ORDER BY SUM(net_profit) DESC LIMIT 100`) forces expensive table scans. Redis **Sorted Sets (`ZSET`)** combine a Hash Table ($O(1)$ lookup) and a Skip List ($O(\log N)$ sorted insert/rank).

[`LeaderboardMetric.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/event/worker/LeaderboardMetric.java) defines two `ZSET` keys:
- `leaderboard:net_profit` (`NET_PROFIT`)
- `leaderboard:wagered` (`WAGERED`)

[`LeaderboardWorkerService.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/event/worker/LeaderboardWorkerService.java) updates both sorted sets atomically via `ZINCRBY` (`zSetOps.incrementScore(...)`) whenever a `GameResolvedEvent` arrives, and degrades gracefully if Redis is unavailable (since PostgreSQL serves as the fallback query source).

---

## Chapter 4: The Dual-Write Problem & Transactional Outbox

### 4.1 Why You Cannot Just Call `rabbitTemplate.send(...)` Inside a `@Transactional` Method
Suppose `DiceGameEngine.play()` commits a bet to PostgreSQL and then calls `rabbitTemplate.send(...)`:
- **Failure Mode A:** PostgreSQL commits, then the app crashes or RabbitMQ is unreachable -> **the event is lost forever**. Stats and leaderboards drift out of sync.
- **Failure Mode B:** You publish to RabbitMQ *before* PostgreSQL commits, then the DB transaction rolls back -> **a ghost event** is processed for a bet that never happened!

### 4.2 The Transactional Outbox Pattern (`OutboxEvent` + `OutboxRelayService`)
CasinoCore solves the Dual-Write problem by writing the event to PostgreSQL **in the exact same ACID transaction** as the game round:

```
[ DiceGameEngine / BlackjackGameEngine (@Transactional) ]
   ├── 1. Debit/Credit Wallet + Save Bet/Round
   ├── 2. DomainEventPublisher.recordGameResolved(...)
   │      ├── INSERT INTO outbox_events (status = PENDING)
   │      └── ApplicationEventPublisher.publishEvent(OutboxCreatedEvent)
   └── COMMIT! (Atomic: both domain row and outbox row commit together)
          │
          ▼ (AFTER_COMMIT)
[ OutboxRelayService.onOutboxCreated(...) ] ──► RabbitTemplate.send(EVENTS_EXCHANGE, routingKey)
          │                                       └── UPDATE outbox_events SET status = SENT
          │
   (Fallback every 5000ms)
[ OutboxSchedulingConfig ] ──► relayPendingEvents() (batch 50, exponential backoff, max 5 attempts)
```

- [`OutboxEvent.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/event/OutboxEvent.java): Stores `eventId` (unique), `eventType`, `aggregateId`, `routingKey` (`game.resolved.dice` or `game.resolved.blackjack`), `payloadJson`, `status` (`PENDING`, `SENT`, `FAILED`), `attempts`, `nextAttemptAt`, and `lastError`.
- [`DomainEventPublisher.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/event/DomainEventPublisher.java): Serializes `GameResolvedEvent`, saves the `OutboxEvent` with `saveAndFlush`, and emits an in-JVM `OutboxCreatedEvent`.
- [`OutboxRelayService.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/event/OutboxRelayService.java):
  1. **Fast Path:** `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)` calls `relayById(...)` in a `PROPAGATION_REQUIRES_NEW` transaction immediately after commit.
  2. **Recovery Path:** [`OutboxSchedulingConfig.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/event/OutboxSchedulingConfig.java) polls `relayPendingEvents()` every `5000 ms` on a dedicated `outbox-relay-1` executor (`BATCH_SIZE = 50`). On failure, it applies exponential backoff (`BASE_BACKOFF_MS = 1000`, `MAX_BACKOFF_MS = 60_000`) up to `MAX_ATTEMPTS = 5` before marking `FAILED`.

---

## Chapter 5: RabbitMQ Topology, Idempotent Consumers & DLQs

### 5.1 Topic Exchange, Worker Queues & DLQ Topology (`RabbitEventConfig`)
[`RabbitEventConfig.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/event/RabbitEventConfig.java) declares:
- **Main Topic Exchange:** `casino.events.exchange` (durable)
- **Dead-Letter Exchange (Direct):** `casino.dlx.exchange` (durable)
- **Routing Pattern:** `game.resolved.#`
- **3 Worker Queues** (each configured with `deadLetterExchange(DLX_EXCHANGE)` and `deadLetterRoutingKey(dlqName)`):
  1. `casino.stats.queue` -> DLQ: `casino.stats.dlq` ([`StatsRabbitListener.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/event/worker/StatsRabbitListener.java))
  2. `casino.leaderboard.queue` -> DLQ: `casino.leaderboard.dlq` ([`LeaderboardRabbitListener.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/event/worker/LeaderboardRabbitListener.java))
  3. `casino.audit.queue` -> DLQ: `casino.audit.dlq` ([`AuditRabbitListener.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/event/worker/AuditRabbitListener.java))

### 5.2 Retry Policy & Dead-Letter Persistence (`DeadLetterRabbitListener`)
`rabbitListenerContainerFactory` attaches a stateless retry interceptor:
- `maxAttempts(3)` with exponential backoff (`500 ms`, multiplier `2.0`, max `5000 ms`)
- `RejectAndDontRequeueRecoverer`: once 3 attempts fail, RabbitMQ rejects the message without requeuing and routes it via `casino.dlx.exchange` to the corresponding `*.dlq`.

[`DeadLetterRabbitListener.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/event/worker/DeadLetterRabbitListener.java) listens on all three DLQs (`STATS_DLQ`, `LEADERBOARD_DLQ`, `AUDIT_DLQ`), extracts `x-first-death-queue`, `x-exception-message` (or `x-first-death-reason`), and persists a [`DeadLetterEvent.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/event/worker/DeadLetterEvent.java) row in PostgreSQL (`dead_letter_events`) for operator inspection.

### 5.3 At-Least-Once Delivery & Idempotent Consumers (`IdempotentEventExecutor`)
Because both `OutboxRelayService` and RabbitMQ provide **at-least-once delivery**, a worker may receive the same `eventId` twice. [`IdempotentEventExecutor.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/event/worker/IdempotentEventExecutor.java) guarantees **exactly-once side effects** per `(consumerGroup, eventId)` using [`ProcessedEvent.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/event/worker/ProcessedEvent.java):

1. Table `processed_events` has a unique constraint `uq_processed_events_group_event` on `(consumer_group, event_id)`.
2. Inside `transactionTemplate.execute(...)`, it checks `existsByConsumerGroupAndEventId(...)`, inserts & flushes `ProcessedEvent`, and runs `work.run()`.
3. If two deliveries race concurrently, the second hits `DataIntegrityViolationException`, verifies the row exists, and safely returns `false` (no-op).

---

## Chapter 6: Real Challenges & Mistakes Solved

### Bug 1: `RabbitEventConfig` `@ConditionalOnBean(ConnectionFactory.class)` Silent Listener Failure
- **Symptom:** In Docker, the application started cleanly with zero errors, `OutboxRelayService` marked events `SENT`, and messages piled up in RabbitMQ—but **none** of the `@RabbitListener` workers (`StatsRabbitListener`, `LeaderboardRabbitListener`, `AuditRabbitListener`, `DeadLetterRabbitListener`) ever consumed a single message!
- **Root Cause:** `RabbitEventConfig` and all four listener classes were annotated with `@ConditionalOnBean(ConnectionFactory.class)`. In Spring Boot, `@ConditionalOnBean` is evaluated during **bean-definition registration**, which can run *before* `RabbitAutoConfiguration` registers its `ConnectionFactory` bean! Because `ConnectionFactory` wasn't registered yet at that exact evaluation phase, Spring silently skipped registering the entire RabbitMQ topology and all four listeners.
- **Fix (Commit `6b736158`):** Removed `@ConditionalOnBean(ConnectionFactory.class)` from `RabbitEventConfig` and all four listeners, keeping only `@ConditionalOnProperty(name = "casino.events.rabbitmq.enabled", havingValue = "true", matchIfMissing = true)`.

### Bug 2: `/ws/casino` Native WebSocket vs SockJS `404` (`Reconnecting / REST Fallback`)
- **Symptom:** The Blackjack UI stayed stuck showing `Reconnecting / REST Fallback` and failed to receive real-time STOMP updates, with browser DevTools showing `404` requests to `/ws/casino/info?t=...`.
- **Root Cause:** `WebSocketConfig.registerStompEndpoints` intentionally registered `/ws/casino` as a **native WebSocket** endpoint (no `.withSockJS()`). Meanwhile, the React hook `useBlackjackSocket.js` was initialized with `webSocketFactory: () => new SockJS('/ws/casino')`. SockJS always begins by fetching `/ws/casino/info` over HTTP—which returned `404` because the backend only spoke native WebSocket on `/ws/casino`.
- **Fix (Commit `4d2bab0`):** Removed `sockjs-client` from `useBlackjackSocket.js` and configured `@stomp/stompjs` `Client` with a native `brokerURL` (`ws://` or `wss://` matching `window.location.protocol` + `//${window.location.host}/ws/casino`).

---

## Chapter 7: Build-It-Alone Blueprint

Follow this blueprint to assemble the real-time + event-driven backbone from scratch:

1. **Configure Native STOMP over WebSocket:**
   - Implement `WebSocketMessageBrokerConfigurer` with `/topic` + `/queue`, `/app`, `/user`, and a dedicated `ThreadPoolTaskScheduler` for `10s/10s` heartbeats.
   - Register `/ws/casino` **without** `.withSockJS()`, and connect from the frontend using native `brokerURL` (`ws://` / `wss://`).
2. **Secure the Handshake:**
   - Add `SessionHandshakeInterceptor` to read `account_id` from the Redis-backed `HttpSession` and reject unauthenticated upgrades with `401`.
   - Add `AccountPrincipalHandshakeHandler` to bind `accountId` as the STOMP `Principal` so `/user/queue/*` is strictly isolated per user.
3. **Wire Redis for Coordination & Leaderboards:**
   - Use `StringRedisTemplate` for `SET ... NX EX` idempotency locks, fixed-window `INCR` rate limiting (`RedisRateLimiterService` failing open), and `ZINCRBY` (`leaderboard:net_profit`, `leaderboard:wagered`).
4. **Implement the Transactional Outbox:**
   - Persist `OutboxEvent` (`PENDING`) in the same `@Transactional` boundary as your domain write.
   - Relay via `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)` + a 5-second `@Scheduled` fallback (`OutboxSchedulingConfig`) with exponential backoff.
5. **Declare RabbitMQ Topology & Idempotent Workers:**
   - Declare a `TopicExchange`, durable worker queues with `x-dead-letter-exchange` + `x-dead-letter-routing-key`, and a `DirectExchange` for DLQs.
   - Guard with `@ConditionalOnProperty` (never `@ConditionalOnBean(ConnectionFactory.class)`).
   - Wrap every consumer in `IdempotentEventExecutor` backed by a unique `(consumer_group, event_id)` constraint in `processed_events`, and persist exhausted messages to `dead_letter_events`.

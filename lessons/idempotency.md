# Distributed Idempotency & Deduplication Architecture

## 1. Introduction
### What is this tool/concept?
**Idempotency** is a mathematical and computer engineering property defined as:
$$f(f(x)) = f(x)$$
In distributed API systems, an operation is **idempotent** if making the identical request multiple times produces the exact same side-effect on the system as making it once. 

An **Idempotency Key** is a unique client-generated token (typically a UUID v4) sent in an HTTP request header (e.g., `Idempotency-Key: 9b1deb4d-3b7d-4bad-9bdd-2b0d7b3dcb6d`) or message envelope. The backend uses this key to detect duplicate transmissions, coordinate concurrent race windows, and guarantee that side-effects (such as placing a casino bet, billing a credit card, or crediting a jackpot payout) occur exactly once.

### A simple, intuitive analogy for how it works
Imagine ordering food at a busy diner counter:
* **Non-Idempotent System**: You ask the chef, *"Make me a hamburger."* You wait 3 minutes. The chef is looking down, and you hear nothing back. You don't know if the chef heard you, or if your voice was drowned out by diner noise. You ask again: *"Make me a hamburger."* The chef now makes you two hamburgers and charges your card twice.
* **Idempotent System with Ticket Number**: You hand the chef an order ticket stamped `#8842` stating *"Make me a hamburger."* If you get anxious 3 minutes later and shout *"Here is ticket #8842 again!"*, the chef glances at the board:
  * If ticket `#8842` is currently sizzling on the grill: the chef says, *"Hold on, order #8842 is already being cooked right now (In Progress / HTTP 409 Conflict)."*
  * If ticket `#8842` was already delivered to your table: the chef points to your table and says, *"Ticket #8842 is already served, here is your receipt copy (Cached Response Replay)."*
  * No duplicate burger is cooked. You are charged once.

### Where does it fit in the modern tech stack?
Idempotency is an end-to-end distributed system safeguard. In CasinoCore:
* **Client / Frontend Layer**: Generates an `Idempotency-Key` UUID before transmitting a bet or withdrawal request. If a network timeout occurs, the client retries using the identical key.
* **API Gateway / Spring Boot Filter Layer**: Intercepts incoming requests, extracts the `Idempotency-Key`, and queries an ultra-fast distributed store (Redis) to acquire an atomic execution lock.
* **Persistence Layer (PostgreSQL)**: Enforces unique database constraints (`UNIQUE (idempotency_key)`) inside the financial ledger transaction, acting as the ultimate, unbreakable guarantee against double-execution.

```
[ Client / Browser ] 
        │
        │ HTTP POST /api/v1/bets (Header: Idempotency-Key: <UUID>)
        ▼
[ Spring Boot Filter / Interceptor ]
        │
        ├── Step 1: Redis SET key "IN_PROGRESS" NX EX 120s
        │     ├── Lock Acquired? ──► Proceed to Business Logic
        │     ├── Key exists & "IN_PROGRESS"? ──► Return HTTP 409 Conflict
        │     └── Key exists & "COMPLETED"? ──► Return Cached HTTP 200 Response
        │
        ▼
[ Core Ledger Transaction (PostgreSQL) ]
        │
        ├── INSERT INTO journal_transactions (idempotency_key, ...)
        └── COMMIT
        │
        ▼
[ Spring Boot Post-Handler ]
        │
        └── Step 2: Redis SET key "{status: 'COMPLETED', body: {...}}" EX 86400s
```

---

## 2. Why We Use It
### What problem does this solve?
1. **The Distributed Two-Generals Problem & Network Timeouts**: When an HTTP client sends a POST request to place a $500 Roulette bet, three points of failure exist:
   * The request was lost before reaching the server (bet not placed).
   * The server crashed while processing (bet partially placed or rolled back).
   * The server succeeded, but the HTTP response was dropped by the network/Wi-Fi router on the return trip.
   The client receives a `504 Gateway Timeout` or `SocketTimeoutException`. The client cannot know whether the bet was accepted. Automated retry mechanisms without idempotency will duplicate the bet.
2. **Double-Click & Rapid-Fire Client Submissions**: Impatient users frequently hammer the "Spin" or "Place Bet" button multiple times within milliseconds.
3. **At-Least-Once Message Queue Delivery**: In message brokers like RabbitMQ or Apache Kafka, network blips or consumer crashes cause messages to be re-delivered. Consumers must be idempotent to avoid re-crediting players.

### What did engineers do before this existed?
* **Client-Side Button Disabling Only**: Disabling the UI button with JavaScript `button.disabled = true`. This is fundamentally insecure and fails if the user refreshes the page, uses automated scripts, or encounters network retry loops.
* **Fragile Time-Window Deduplication**: Checking if the user made an identical bet within the last 2 seconds (`SELECT * FROM bets WHERE user_id = ? AND created_at > NOW() - INTERVAL '2 SECONDS'`). This breaks legitimate rapid betting strategies (e.g. multi-hand blackjack or rapid roulette re-bets).

### What are the primary benefits for a business or engineering team?
* **Zero Financial Loss from Double-Spend**: Eliminates accidental duplicate debits and payouts.
* **Safe Automatic Retries**: Mobile and web clients can safely implement exponential backoff retry algorithms on network dropped packets without risk of duplicate execution.
* **Regulatory Compliance**: Gambling commissions mandate that players are never billed twice for identical game rounds due to communication disruptions.

---

## 3. How It Works Internally
### High-level architecture (core engine, protocols, data structures)
An industrial idempotency engine handles three distinct execution phases:
1. **The In-Flight Race Window (Acquisition)**: Preventing two threads from processing the same key at the exact same microsecond.
2. **The Execution Phase (Persistence)**: Executing domain logic inside an atomic database transaction.
3. **The Replay Phase (Response Caching)**: Returning the identical HTTP status and payload if a previously completed key is re-transmitted.

#### Architectural State Machine
```
                  ┌──────────────────────┐
                  │ Incoming Request +   │
                  │   Idempotency-Key    │
                  └──────────┬───────────┘
                             │
                  Check Redis / DB Record
                             │
         ┌───────────────────┼───────────────────┐
         ▼                   ▼                   ▼
    [ Key Not Found ]   [ IN_PROGRESS ]    [ COMPLETED ]
         │                   │                   │
  Acquire Atomic Lock    Return 409         Replay Cached
  (SET NX EX 60s)         Conflict          Payload (HTTP 200)
         │               (Try Again Later)
  Process Ledger
         │
   Success?
   ├── YES ──► Save response payload in Redis/DB (TTL: 24h) ──► Return 200 OK
   └── NO  ──► Release lock (DEL) ──► Return Error (400/500)
```

### Key concepts and vocabulary
* **Idempotency Key Scope**: A key must be scoped to the authenticated user ID (`tenant_id:user_id:idempotency_key`) to prevent malicious actors from guessing keys or poisoning the cache for other players.
* **HTTP 409 Conflict vs 429 Too Many Requests**: 
  * If a request arrives with an idempotency key currently marked as `IN_PROGRESS`, the server returns `HTTP 409 Conflict` (indicating a concurrent request with the same identity is currently mutating state) or `HTTP 425 Too Early`.
* **Cached Response Replay**: Returning the exact payload and headers originally generated, including business IDs, timestamps, and status codes. The client does not know whether the response was computed fresh or replayed from cache.
* **Payload Hashing (Collision Detection)**: If a client re-uses an idempotency key but passes a *different* request payload (e.g. key `abc` used first for $50, then key `abc` used for $500), the server must reject the request with `HTTP 422 Unprocessable Entity` or `HTTP 400 Bad Request` ("Idempotency key reused with mismatched request parameters"). This is achieved by storing SHA-256(request_body) alongside the key.

### Underlying OS, network, or engine mechanics it relies on
* **Redis `SET NX EX` (Atomic String Primitives)**:
  Uses Redis's single-threaded command evaluation. `SET key value NX EX 120` evaluates atomically in memory. The OS networking stack delivers the TCP packet to the Redis epoll event loop; no two concurrent threads can acquire the `NX` (Not Exists) condition simultaneously.
* **PostgreSQL Unique B-Tree Index Constraints**:
  At the database engine level, an index with a `UNIQUE` constraint creates a B-Tree structure. When two concurrent transactions attempt to insert the same `idempotency_key`:
  1. Transaction 1 writes the tuple and locks the index leaf page.
  2. Transaction 2 detects a duplicate leaf key and waits on Transaction 1's XID (Transaction ID lock).
  3. When Transaction 1 commits, Transaction 2 immediately aborts with `ERROR: duplicate key value violates unique constraint "uq_journal_idempotency_key"`.

---

## 4. Real-Life Scenarios & Behaviors
### Scenario A: Local Development
* **Implementation via Spring Boot HandlerInterceptor**:
```java
@Component
public class IdempotencyInterceptor implements HandlerInterceptor {

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String key = request.getHeader("Idempotency-Key");
        if (key == null || !"POST".equalsIgnoreCase(request.getMethod())) {
            return true; // Skip non-mutating or non-keyed requests
        }

        String userId = SecurityContextHolder.getContext().getAuthentication().getName();
        String redisKey = "idempotency:" + userId + ":" + key;

        // Atomic lock acquisition: Set if Not Exists with 60 second TTL
        Boolean acquired = redisTemplate.opsForValue()
                .setIfAbsent(redisKey, "IN_PROGRESS", Duration.ofSeconds(60));

        if (Boolean.FALSE.equals(acquired)) {
            String existingVal = redisTemplate.opsForValue().get(redisKey);
            if ("IN_PROGRESS".equals(existingVal)) {
                response.setStatus(HttpStatus.CONFLICT.value());
                response.getWriter().write("{\"error\": \"Concurrent request in progress\"}");
                return false;
            } else {
                // Replay cached JSON response
                response.setStatus(HttpStatus.OK.value());
                response.setContentType("application/json");
                response.getWriter().write(existingVal);
                return false;
            }
        }

        request.setAttribute("IDEMPOTENCY_REDIS_KEY", redisKey);
        return true;
    }
}
```
* **Debugging**: Developers use `redis-cli` to inspect keys:
```bash
redis-cli GET "idempotency:user_123:bet_token_456"
```

### Scenario B: CI/CD & Testing
* **Concurrent Race Test (Simulating Double-Click)**:
  Using a multithreaded test with Java's `CountDownLatch` or `ExecutorService` to fire 20 parallel threads targeting the same endpoint with the exact same `Idempotency-Key`:
```java
@Test
void testConcurrentDuplicateRequests_OnlyOneSucceeds() throws Exception {
    int threadCount = 20;
    ExecutorService executor = Executors.newFixedThreadPool(threadCount);
    CountDownLatch latch = new CountDownLatch(1);
    AtomicInteger successCount = new AtomicInteger(0);
    AtomicInteger conflictCount = new AtomicInteger(0);

    String sharedKey = UUID.randomUUID().toString();

    for (int i = 0; i < threadCount; i++) {
        executor.submit(() -> {
            try {
                latch.await(); // Synchronize all threads to fire simultaneously
                ResponseEntity<String> res = restTemplate.exchange(
                    "/api/v1/bets", HttpMethod.POST, createHttpEntity(sharedKey), String.class);
                if (res.getStatusCode() == HttpStatus.OK) successCount.incrementAndGet();
            } catch (HttpClientErrorException.Conflict e) {
                conflictCount.incrementAndGet();
            }
        });
    }

    latch.countDown(); // Start race
    executor.shutdown();
    executor.awaitTermination(5, TimeUnit.SECONDS);

    assertEquals(1, successCount.get(), "Only 1 bet should execute");
    assertEquals(19, conflictCount.get(), "19 duplicate requests must be rejected with 409 Conflict");
}
```

### Scenario C: Production Scale
* **High Availability with Redis Cluster**:
  In a distributed Kubernetes cluster with 20 Spring Boot pods, pods do not share local memory. Redis acts as the centralized coordinator.
* **Storage Optimization & TTLs**:
  Keeping cached responses forever would exhaust RAM.
  * `IN_PROGRESS` lock TTL: **60 to 120 seconds** (covers longest possible transaction execution or gateway timeout).
  * `COMPLETED` response cache TTL: **24 hours to 7 days** (covers any realistic client retry window).
  * Permanent audit history is retained in PostgreSQL `journal_transactions` table with an indexed `idempotency_key` column.

### Scenario D: Failure & Recovery
* **Crash While `IN_PROGRESS` (Zombie Locks)**:
  What happens if Spring Boot acquires the `IN_PROGRESS` lock, but the Kubernetes pod is suddenly killed (`OOMKilled` or node restart) before it can write the response or release the lock?
  * *Resolution*: The `EX 60` parameter ensures the lock automatically expires after 60 seconds. When the client retries after 60 seconds, the lock is gone. The client's retry can proceed.
* **Two-Phase Commit Desynchronization (Redis vs Postgres)**:
  What if PostgreSQL commits the financial ledger transaction, but Redis crashes before the response payload can be cached?
  * *Resolution*: When the client retries, Redis doesn't have the key, so the request reaches PostgreSQL. The database throws a `UniqueConstraintViolationException` on `idempotency_key`. The application catches this exception, queries the existing journal transaction from PostgreSQL, builds the success response, and saves it to Redis.

---

## 5. Interview Cheat Sheet
### Top 3 questions recruiters/senior engineers ask about this topic

#### 1. How does an idempotency key prevent double-spending during an unstable network connection?
*Model Answer*: 
"When a client sends a mutating request, it attaches a unique `Idempotency-Key` UUID. If the server successfully commits the transaction but the network connection drops before the client receives the HTTP 200 response, the client's automated retry sends the exact same key. The server intercepts the key, discovers that the operation was already processed, and immediately returns the cached original response without re-executing ledger deductions or domain logic. This eliminates double-spending caused by network drops and client retries."

#### 2. What happens if two identical requests with the same idempotency key hit two different application servers at the exact same millisecond?
*Model Answer*:
"This creates a distributed race condition. We resolve this by acquiring an atomic distributed lock in Redis using `SET key IN_PROGRESS NX EX <ttl>`. Because Redis processes commands sequentially on its single-threaded event loop, exactly one server will successfully acquire the lock and proceed to business logic. The second server receives a `null`/false response from `SET NX` and immediately terminates the request with `HTTP 409 Conflict`. As a secondary fail-safe, the database enforces a `UNIQUE` constraint on the `idempotency_key` column inside the ledger transaction."

#### 3. Why shouldn't you delete an idempotency key from Redis as soon as the request finishes successfully?
*Model Answer*:
"Deleting the key upon success is an anti-pattern. If you delete the key, you destroy the memory of the transaction. If the client experienced a network timeout on the response and retries 500 milliseconds later, deleting the key would cause the server to treat the retry as a brand new request, resulting in a duplicate execution! Instead, upon successful execution, the key's value should be updated from `IN_PROGRESS` to the serialized response body (with an appropriate TTL like 24 hours) so subsequent retries receive a replay of the original response."

### Keywords you must mention in an interview
* **At-Least-Once Delivery vs Exactly-Once Semantics**
* **Redis `SET NX EX` (Atomic Lock Acquisition)**
* **Cached Response Replay**
* **HTTP 409 Conflict vs HTTP 200 Cached Replay**
* **PostgreSQL Unique B-Tree Constraints**
* **Payload Hashing / Collision Verification**
* **Zombie Lock TTL Expiration**
* **Idempotency Key Scoping (`tenant:user:key`)**

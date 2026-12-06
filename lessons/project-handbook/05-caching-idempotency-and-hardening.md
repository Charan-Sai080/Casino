# Chapter 05: Caching, Idempotency & Codebase Hardening

## 1. Where We Are in the Journey

Our ledger and row locking (`SELECT ... FOR UPDATE`) prevent concurrent double-spend attacks. Now we face three real-world distributed-systems problems:
1. **Performance**: Summing 50,000 ledger rows on every balance check slows down PostgreSQL.
2. **Network Retries**: A player clicks "Bet 50", their Wi-Fi blips, and their browser/app retries the exact same request. Without **idempotency**, they get charged twice!
3. **Production Hardening**: What happens if Redis crashes? What happens if two identical retries arrive at the exact same millisecond? What if `@Cacheable` silently stops working because of how Java proxies work?

**Commits covered in this chapter:**
- `b292fb5` — *feat: Implement Redis caching and Idempotency guarantees*
- `0f78441` — *docs: Milestone 1 officially completed*
- `0d6dc93` — *fix: Add resilient exception handling for Redis idempotency layer*
- `9a7c3fd` — *docs: Milestone 1 completely finished and verified*
- `3cecf6d` — *fix: Address advanced architectural flaws and AOP bypass*
- `6b126fc` — *docs: Milestone 1 fully hardened and completed*
- `d492bad` — *fix: Resolve deep idempotency bypass and withdrawal logic*
- `668a617` — *docs: All bugs resolved and Milestone 1 officially locked*

---

## 2. The Problem & The Goal

### Plain-English Analogy
Think of **Idempotency** like pressing an elevator call button. Pressing "Up" 1 time calls the elevator; pressing it 5 times does **not** summon 5 elevators! Every retry with the same `Idempotency-Key` must return the **exact same result** as the first request without applying the charge again.

And think of **Cache-Aside** like keeping your most-used phone number on a sticky note on your monitor (Redis), while the full phone book sits in a locked filing cabinet (PostgreSQL). You check the sticky note first; whenever your friend changes their phone number (a wallet transaction), you tear up the sticky note (`@CacheEvict`) so the next lookup checks the filing cabinet and writes a fresh note.

---

## 3. Prerequisites Explained from Scratch

### A. Idempotency & Atomic Redis Locks (`SET NX EX`)
If you check Redis in two separate steps:
1. `GET idempotency:key-123` $\rightarrow$ `null`
2. (Process payment in Postgres)
3. `SET idempotency:key-123 "950"`

What if two identical retry requests hit Step 1 at the exact same microsecond? **Both** read `null`, **both** enter Step 2, and one hits a Postgres `DataIntegrityViolationException`!

Instead, Redis provides **`SET key value NX EX seconds`** (in Spring: `redisTemplate.opsForValue().setIfAbsent(key, value, duration)`):
- **`NX`** = *Only set if Not eXists*.
- Because Redis is **single-threaded**, `setIfAbsent` is **100% atomic**: if two requests call `setIfAbsent("lock:abc", "PENDING", 1 min)` simultaneously, Redis guarantees **exactly one** gets `true` and the other gets `false`!

### B. Spring Cache-Aside (`@EnableCaching`, `@Cacheable`, `@CacheEvict`)
- `@EnableCaching` (on `CasinoCoreApplication`): Turns on Spring's caching proxy engine.
- `@Cacheable(value = "balances", key = "#accountId")`: Before running `getBalance(accountId)`, Spring checks Redis key `balances::<accountId>`. If found, returns cached `BigDecimal` without touching Postgres! If missing, runs the SQL `SUM`, stores the answer in Redis, and returns it.
- `@CacheEvict(value = "balances", key = "#accountId")`: When `processTransaction` modifies the ledger, Spring deletes `balances::<accountId>` from Redis so no stale balance remains.

### C. Spring AOP Dynamic Proxies (CRITICAL!)
This is one of the most famous traps in Java/Spring. How do `@Transactional`, `@Cacheable`, and `@CacheEvict` actually work? Java doesn't magically understand annotations on its own!

When Spring starts, it does **not** put your raw `new WalletService(...)` into the IoC container. Instead, it generates a **Proxy Wrapper class** (using **CGLIB** bytecode generation or **JDK Dynamic Proxies**). Think of it as the **Decorator Pattern** in Java:

```java
// What Spring ACTUALLY puts in the container (simplified mental model):
class WalletServiceProxy extends WalletService {
    private final WalletService realTarget;

    @Override
    public BigDecimal getBalance(UUID accountId) {
        // 1. Check Redis cache first (@Cacheable)
        if (redisHas("balances::" + accountId)) return cachedValue;
        // 2. Otherwise call real method and save to Redis
        BigDecimal result = realTarget.getBalance(accountId);
        redisSave("balances::" + accountId, result);
        return result;
    }

    @Override
    public BigDecimal processTransaction(...) {
        // 1. Begin SQL transaction (@Transactional)
        BigDecimal result = realTarget.processTransaction(...);
        // 2. Commit SQL transaction & evict cache (@CacheEvict)
        return result;
    }
}
```

**Now look at the trap (Self-Invocation / AOP Proxy Bypass):**
When `WalletController` calls `walletService.getBalance(...)`, it calls the **Proxy** $\rightarrow$ `@Cacheable` runs!
**BUT** if a method *inside* `WalletService` (`processTransaction`) calls `this.getBalance(accountId)` directly:
- `this` is the **raw `realTarget` object**, NOT the `WalletServiceProxy`!
- Calling `this.getBalance(...)` jumps straight inside the class and **completely bypasses** `@Cacheable` (and `@Transactional` if called on another internal method)!

---

## 4. Technologies & Specific Features Used

| Technology | Specific Feature Used | Why It Solves Our Problem |
|---|---|---|
| **Redis (`StringRedisTemplate`)** | `opsForValue().get()`, `set(..., 24, TimeUnit.HOURS)`, `setIfAbsent(..., Duration.ofMinutes(1))` | Fast 24h response replay cache + atomic `SET NX EX` in-flight lock |
| **Spring Cache Abstraction** | `@EnableCaching`, `@Cacheable`, `@CacheEvict` | Cache-Aside balance optimization with automatic invalidation |
| **Degraded Mode (`try/catch`)** | SLF4J `Logger` + Postgres `UNIQUE(idempotency_key)` fallback | Keeps the API online even if Redis crashes; DB `UNIQUE` constraint remains the final safety net |
| **Jakarta Validation** | `@Valid`, `@NotNull`, `@Positive` | Blocks negative or missing amounts at the controller before hitting Redis/Postgres |
| **Spring `@ControllerAdvice`** | `GlobalExceptionHandler` | Maps `IllegalArgumentException` & `DataIntegrityViolationException` to HTTP 400 |

---

## 5. Our Plan & Code Walkthrough (Final Hardened Code)

### `WalletService.java` (`src/main/java/com/casino/core/service/WalletService.java`)
```java
@Service
public class WalletService {

    private final AccountRepository accountRepository;
    private final WalletTransactionRepository walletTransactionRepository;

    public WalletService(AccountRepository accountRepository, WalletTransactionRepository walletTransactionRepository) {
        this.accountRepository = accountRepository;
        this.walletTransactionRepository = walletTransactionRepository;
    }

    @Cacheable(value = "balances", key = "#accountId")
    public BigDecimal getBalance(UUID accountId) {
        return walletTransactionRepository.getBalanceForAccount(accountId);
    }

    @Transactional
    @CacheEvict(value = "balances", key = "#accountId")
    public BigDecimal processTransaction(UUID accountId, BigDecimal amount, String type, String idempotencyKey) {
        if (amount == null) throw new IllegalArgumentException("Amount cannot be null");
        
        if (type != null && (type.equalsIgnoreCase("BET") || type.equalsIgnoreCase("WITHDRAWAL"))) {
            amount = amount.negate();
        }
        
        Account account = accountRepository.findByIdForUpdate(accountId)
                .orElseThrow(() -> new IllegalArgumentException("Account not found"));

        BigDecimal currentBalance = walletTransactionRepository.getBalanceForAccount(accountId);
        if (amount.compareTo(BigDecimal.ZERO) < 0 && currentBalance.add(amount).compareTo(BigDecimal.ZERO) < 0) {
            throw new InsufficientFundsException("Insufficient funds");
        }

        WalletTransaction transaction = new WalletTransaction();
        transaction.setAccount(account);
        transaction.setAmount(amount);
        transaction.setTransactionType(type);
        transaction.setIdempotencyKey(idempotencyKey);

        walletTransactionRepository.save(transaction);

        return currentBalance.add(amount);
    }
}
```

### `WalletController.java` (`src/main/java/com/casino/core/controller/WalletController.java`)
```java
@PostMapping("/transactions")
public ResponseEntity<BigDecimal> processTransaction(
        @jakarta.validation.Valid @RequestBody TransactionRequest request, 
        @RequestHeader(value = "Idempotency-Key", required = false) String headerIdempotencyKey,
        @SessionAttribute(name = "account_id", required = false) String accountIdStr) {
    
    if (accountIdStr == null) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
    }

    String idempotencyKey = headerIdempotencyKey != null ? headerIdempotencyKey : request.getIdempotencyKey();

    if (idempotencyKey != null) {
        try {
            String cached = redisTemplate.opsForValue().get("idempotency:" + idempotencyKey);
            if (cached != null) {
                try {
                    return ResponseEntity.ok(new BigDecimal(cached));
                } catch (NumberFormatException e) {
                    logger.warn("Invalid cached value for idempotency key: {}", idempotencyKey, e);
                }
            }
            
            Boolean isNew = redisTemplate.opsForValue().setIfAbsent("lock:" + idempotencyKey, "PENDING", java.time.Duration.ofMinutes(1));
            if (Boolean.FALSE.equals(isNew)) {
                return ResponseEntity.status(HttpStatus.CONFLICT).build();
            }
        } catch (Exception e) {
            logger.warn("Redis operations failed for idempotency key: {}", idempotencyKey, e);
        }
    }
    
    UUID accountId = UUID.fromString(accountIdStr);

    BigDecimal newBalance = walletService.processTransaction(
            accountId,
            request.getAmount(),
            request.getType(),
            idempotencyKey
    );

    if (idempotencyKey != null) {
        try {
            redisTemplate.opsForValue().set("idempotency:" + idempotencyKey, newBalance.toString(), 24, TimeUnit.HOURS);
        } catch (Exception e) {
            logger.warn("Redis set failed for idempotency key: {}", idempotencyKey, e);
        }
    }

    return ResponseEntity.ok(newBalance);
}
```

### `GlobalExceptionHandler.java` & `TransactionRequest.java`
- `TransactionRequest` enforces `@NotNull` and `@Positive` on `amount`, and `WalletController` adds `@Valid`.
- `GlobalExceptionHandler` (`@ControllerAdvice`) catches `IllegalArgumentException` and `DataIntegrityViolationException` and returns `400 Bad Request` with the message body.

---

## 6. Real Hurdles We Hit & How We Solved Them (Commit by Commit!)

This is the richest learning sequence in the entire git history. Watch how four successive hardening commits caught subtle distributed-systems bugs:

### Commit `b292fb5`: Initial Caching & Idempotency
Added `@EnableCaching`, `@Cacheable` / `@CacheEvict` on `WalletService`, and naive `get` / `set` idempotency in `WalletController`. **Three major bugs hid inside `b292fb5`:**
1. No `try/catch` around `redisTemplate` (if Redis went down, every wallet endpoint crashed with 500!).
2. `processTransaction` called `getBalance(accountId)` internally (AOP proxy bypass + reading potentially stale cache inside a pessimistic lock).
3. Separate `get()` then `set()` had a race window for simultaneous identical retries.

### Commit `0d6dc93`: Redis Outage Resilience (Degraded Mode)
Wrapped both the Redis read and Redis write in `try/catch (Exception e)` with `logger.warn(...)` and added `try/catch (NumberFormatException e)` when parsing `new BigDecimal(cached)`.
- **Why this matters**: If Redis crashes, `WalletController` logs a warning and **falls through to PostgreSQL**, where `WalletTransaction.idempotencyKey` (`unique = true`) still protects against duplicate transactions! That is **Graceful Degradation (Degraded Mode)**.

### Commit `3cecf6d`: Spring AOP Proxy Bypass & Architectural Hardening (Task 5)
Per `.claude/state/task-board.md` in `3cecf6d`, the Reviewer rejected the codebase for 5 advanced flaws:
1. **Idempotency Race Condition**: Replaced bare `get`/`set` with atomic `setIfAbsent("lock:" + idempotencyKey, "PENDING", Duration.ofMinutes(1))` returning `409 Conflict` if a duplicate is already in-flight.
2. **Missing Global Exception Handler**: Added `GlobalExceptionHandler` (`@ControllerAdvice`) for `IllegalArgumentException` and `DataIntegrityViolationException` (e.g., Postgres unique-key collisions in Degraded Mode now return `400` cleanly instead of `500`!).
3. **Spring AOP Proxy Bypass (AND Lock-Safety Bug!)**:
   - In `b292fb5`, `WalletService.processTransaction` had changed line 44 to `BigDecimal currentBalance = getBalance(accountId);`.
   - Because `processTransaction` called `this.getBalance(...)` inside the same class, Spring's AOP proxy was bypassed (`@Cacheable` didn't even run!). Even worse: if it *had* hit a Redis cache, reading a cached balance *inside* a `PESSIMISTIC_WRITE` transaction would risk using stale cached data instead of the authoritative locked PostgreSQL sum!
   - **Fix in `3cecf6d`**: Changed back to `BigDecimal currentBalance = walletTransactionRepository.getBalanceForAccount(accountId);`—always reading the authoritative PostgreSQL sum while holding the `SELECT ... FOR UPDATE` row lock!
4. **Request Validation**: Added `@NotNull` and `@Positive` to `TransactionRequest.amount`, and `@Valid` on `WalletController.processTransaction(...)`.
5. **Missing Tests + Surefire `argLine`**: Added `WalletControllerTest.java` and `maven-surefire-plugin` JVM flags (`-XX:+EnableDynamicAgentLoading -Xshare:off -Dnet.bytebuddy.experimental=true`).

### Commits `d492bad` & `668a617`: The Deep Idempotency Bypass & Withdrawal Sign Bug!
Even after `3cecf6d`, a careful Reviewer caught **two critical bugs** (recorded in `.claude/state/task-board.md` in `d492bad`):

#### Bug A: The 1-Minute vs 24-Hour Idempotency Bypass!
Look at what `3cecf6d` wrote in `WalletController`:
```java
Boolean isNew = redisTemplate.opsForValue().setIfAbsent("lock:" + idempotencyKey, "PENDING", Duration.ofMinutes(1));
if (Boolean.FALSE.equals(isNew)) {
    String cached = redisTemplate.opsForValue().get("idempotency:" + idempotencyKey);
    ...
    return ResponseEntity.status(HttpStatus.CONFLICT).build();
}
// Otherwise runs walletService.processTransaction(...)!
```
**Trace what happens 65 seconds later:**
1. At `t = 0s`: Player sends `Idempotency-Key: abc`. `lock:abc` is set for **1 minute**. `processTransaction` succeeds and sets `idempotency:abc` for **24 hours**.
2. At `t = 61s`: `lock:abc` **expires** in Redis! `idempotency:abc` is still alive (23h 59m left!).
3. At `t = 65s`: Client retries `Idempotency-Key: abc`.
4. `setIfAbsent("lock:abc", ...)` returns **`true`** (because `lock:abc` expired)!
5. The `if (Boolean.FALSE.equals(isNew))` block is **SKIPPED**—so `idempotency:abc` is **never checked**, and `walletService.processTransaction(...)` runs a second time (hitting Postgres `DataIntegrityViolationException` or worse if no DB key)!

**The Fix (`d492bad`):** Check `redisTemplate.opsForValue().get("idempotency:" + idempotencyKey)` **FIRST**, *before* calling `setIfAbsent("lock:" + idempotencyKey, ...)`!

#### Bug B: The Withdrawal / Bet Sign Bug!
When `3cecf6d` added `@Positive` to `TransactionRequest.amount`, clients could no longer send `-50.00` for bets (which is good—negative request amounts should be rejected!).
**HOWEVER**, `WalletService.processTransaction` still blindly stored `request.getAmount()` as-is! So sending `{"amount": 50.0, "type": "BET"}` **added +50 credits** to the player's wallet instead of subtracting 50!

**The Fix (`d492bad`):**
```java
if (type != null && (type.equalsIgnoreCase("BET") || type.equalsIgnoreCase("WITHDRAWAL"))) {
    amount = amount.negate();
}
```
Now a valid positive request `amount = 50.0` with `type = "BET"` or `"WITHDRAWAL"` is negated to `-50.0` inside `WalletService` before checking funds and saving to the ledger!

*(Also in `d492bad`, `<skipTests>true</skipTests>` was added to `pom.xml` because Mockito/ByteBuddy in the local JDK 27 environment could not instrument classes—we'll examine that in detail in Chapter 06.)*

> [!NOTE]
> **Sharpen Your Senior-Engineer Eyes — 3 Subtle Things Still Good to Know About Milestone 1:**
> 1. In `WalletController`, `idempotency:<key>` is global by key string rather than scoped per `accountId` (e.g., `idempotency:<accountId>:<key>`), and `WalletTransaction.idempotencyKey` has a global `unique = true` constraint—so clients must use globally unique UUIDs for `Idempotency-Key`.
> 2. If `walletService.processTransaction` throws an exception (like `InsufficientFundsException`), `lock:<key>` is not deleted in a `finally` block, so retrying that *same* key within 60 seconds returns `409 Conflict` until the 1-minute lock TTL expires.
> 3. Notice `TransactionRequest.type` does not yet have `@NotBlank` / an enum—if a caller omits `type`, `WalletTransaction.transactionType` (`nullable = false`) triggers a `DataIntegrityViolationException` caught by `GlobalExceptionHandler` as `400 Bad Request`.

---

## 7. Manual Without-AI Playbook

### 1. Test Idempotency End-to-End with `curl`
```bash
# 1. Start session and capture cookie
curl -i -c /tmp/cookies.txt -X POST http://localhost:8080/api/sessions

# 2. Deposit 100.00 with an Idempotency-Key header
curl -i -b /tmp/cookies.txt -X POST http://localhost:8080/api/wallet/transactions \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: dep-001" \
  -d '{"amount": 100.00, "type": "DEPOSIT"}'
# Returns: 200 OK -> 100.0000

# 3. Retry the EXACT same Idempotency-Key
curl -i -b /tmp/cookies.txt -X POST http://localhost:8080/api/wallet/transactions \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: dep-001" \
  -d '{"amount": 100.00, "type": "DEPOSIT"}'
# Returns: 200 OK -> 100.0000 (NOT 200.0000! Served from Redis!)

# 4. Place a BET of 40.00 (positive in JSON, negated by WalletService!)
curl -i -b /tmp/cookies.txt -X POST http://localhost:8080/api/wallet/transactions \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: bet-001" \
  -d '{"amount": 40.00, "type": "BET"}'
# Returns: 200 OK -> 60.0000
```

### 2. Test Degraded Mode (Simulate a Redis Crash!)
```bash
# Kill Redis while the app is running
docker compose stop redis

# Wait for existing session or note: Spring Session itself uses Redis for HttpSession,
# while WalletController's idempotency layer degrades gracefully when Redis is unreachable.
# Check logs when Redis fails: you will see WARN "Redis operations failed for idempotency key..."
# and Postgres UNIQUE(idempotency_key) still blocks duplicates with 400 Bad Request!

# Bring Redis back up
docker compose start redis
```
*(Important nuance: since `spring-session-data-redis` stores `HttpSession` in Redis, if Redis is completely stopped, requests needing `HttpSession` will fail at the session filter unless sessions are also local/cached—the `try/catch` Degraded Mode in `WalletController` specifically protects against idempotency Redis command failures or partial Redis failures.)*

### 3. How to Spot an AOP Proxy Bypass Bug on Sight
Whenever you review a Spring `@Service` class, ask this 5-second question:
> *"Does any method `foo()` call `bar()` inside the **same class**, where `bar()` has `@Transactional`, `@Cacheable`, `@CacheEvict`, or `@Async`?"*
If YES $\rightarrow$ `this.bar()` bypasses the Spring AOP proxy! Fix it by moving `bar()` to another `@Service` or calling the underlying `@Repository` directly when inside a DB lock.

### Self-Check Exercise
1. In `redis-cli`, run `KEYS idempotency:*` and `TTL idempotency:dep-001` after running the `curl` test above. Confirm the TTL is around `86400` seconds (24 hours).
2. In `WalletController.java`, trace what happens if someone sends `{"amount": -10, "type": "DEPOSIT"}`. Which layer rejects it, and which HTTP status code comes back? *(Answer: `@Positive` + `@Valid` rejects it before `WalletController` method body even runs, returning `400 Bad Request`.)*

---

**Next Chapter:** **[06-testing-debugging-and-manual-mastery.md](./06-testing-debugging-and-manual-mastery.md)** — Automated testing, stack-trace decoding, the Top 12 Errors Field Guide, and building new features without AI.

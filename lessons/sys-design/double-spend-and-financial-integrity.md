# Double-Spend Prevention & Financial Integrity Architecture

> **How CasinoCore enforces absolute balance consistency, eliminates race conditions, and guarantees zero financial corruption under massive concurrent load.**

---

## 1. Problem Statement & User Experience Objectives

### 1.1 The User-Facing Failure Modes in Naive Designs
In a financial or gambling application, race conditions are not theoretical edge cases; they are actively hunted by automated attack scripts and triggered accidentally by ordinary users. Consider a user with exactly **$100.00** in their wallet who opens two browser tabs or double-clicks a **"Spin $100"** button within a 2-millisecond window:

1. **The Double-Debit Anomaly**: Both requests read `balance = $100.00`. Both deduct `$100.00`. The user gets two spins ($200 of action) while paying only $100, driving the house into immediate negative equity.
2. **The Negative Balance Glitch**: If Request A deducts $100 and Request B deducts $100 concurrently, without database-level constraints, the balance can plunge to `-$100.00`. If the user immediately logs out or abandons the account, the platform suffers unrecoverable capital loss.
3. **The Duplicate Network Retry Debacle**: The user clicks "Spin". The server deducts $100, determines a loss, but a 4G/5G mobile tower handover drops the HTTP `200 OK` response packet. The client's Axios/Fetch layer auto-retries the request with exponential backoff. The server treats this as a brand-new spin, deducting *another* $100 without the player's consent.
4. **Floating-Point Imprecision**: Storing currency as `FLOAT` or `DOUBLE` in SQL or Java causes IEEE-754 precision drift:
   $$0.10 + 0.20 = 0.30000000000000004$$
   Over 10,000,000 game rounds, fractional cents accumulate into thousands of dollars in unreconciled balance variance.

### 1.2 User Experience (UX) Objectives
* **Sub-50ms Synchronous Latency (p99)**: Financial safety checks must never cause observable UI stutter. Lock acquisition and validation must occur in sub-millisecond in-memory windows.
* **Instantaneous Optimistic/Deterministic Feedback**:
  * If an identical request is already being processed, the UI must immediately display a subtle *"Spin in progress..."* spinner rather than crashing with an unhandled 500 error.
  * If a completed spin is retransmitted (due to a dropped response), the system must seamlessly replay the original outcome without debiting the wallet again.
* **Predictable Error Handling**: If balance is insufficient, return an explicit HTTP `400 Bad Request` with machine-readable error code `INSUFFICIENT_FUNDS` and current balance within 15ms.
* **Absolute Incorruptibility**: The system must guarantee that:
  $$\sum \text{User Balances} + \sum \text{House Profits} = \sum \text{Deposits} - \sum \text{Withdrawals}$$
  Every single cent is backed by an immutable ledger entry.

### 1.3 Scale Considerations
* **Concurrency**: 10,000 concurrent active players generating up to 2,500 financial transactions/sec at peak hours.
* **Contention**: High contention occurs on popular shared accounts (e.g., jackpot pool accounts, VIP high-roller wallets, house vault ledger accounts).
* **Network Volatility**: Mobile clients experiencing 200ms–1500ms packet jitter, sudden drops, and duplicate delivery from retry libraries.

---

## 2. Architectural Blueprint & Component Interaction

To satisfy both sub-50ms latency and zero financial corruption, CasinoCore implements a **4-layer defense-in-depth model**:
1. **Client Tier**: Idempotency Key generation.
2. **Edge / Memory Tier**: Redis Distributed Lock with short TTL for rapid deduplication.
3. **Database Concurrency Tier**: PostgreSQL pessimistic row-level locking (`SELECT FOR UPDATE`).
4. **Persistence & Ledger Tier**: Immutable double-entry bookkeeping ledger with strict database `CHECK (balance >= 0)` constraints.

### 2.1 Component Interaction Diagram

```
[ Client / Browser ]
        │
        │ 1. POST /api/v1/wallet/debit
        │    Headers: { Idempotency-Key: "550e8400-e29b-41d4-a716-446655440000" }
        │    Body:    { accountId: 101, amount: 100.00, gameRoundId: "rnd_88291" }
        ▼
[ Spring Boot Filter: IdempotencyInterceptor ]
        │
        ├── 2. Redis SET idempotency:550e8400... "IN_PROGRESS" NX EX 30
        │      ├── Key Exists & "IN_PROGRESS"? ──► Return HTTP 409 Conflict ("In Flight")
        │      ├── Key Exists & Cached Response? ──► Return Cached HTTP 200 OK (Instant Replay)
        │      └── Key Acquired (OK)? ───────────► Proceed to Core Logic
        ▼
[ Core Wallet Service: @Transactional ]
        │
        ├── 3. Acquire Distributed Lock: SET lock:account:101 <token> NX PX 3000
        │      (Protects multiple requests for same account with different keys)
        │
        ├── 4. PostgreSQL: Begin Transaction (ISOLATION LEVEL READ COMMITTED)
        │      │
        │      ├── 5. SELECT id, balance FROM accounts WHERE id = 101 FOR UPDATE;
        │      │      (Postgres acquires Exclusive Row Lock; blocks concurrent threads)
        │      │
        │      ├── 6. Validation: balance >= 100.00?
        │      │      └── NO  ──► Throw InsufficientFundsException (Rollback)
        │      │      └── YES ──► Continue
        │      │
        │      ├── 7. UPDATE accounts SET balance = balance - 100.00 WHERE id = 101;
        │      │
        │      ├── 8. INSERT INTO journal_entries (idempotency_key, reference, created_at)
        │      │      VALUES ('550e8400...', 'rnd_88291', NOW());
        │      │      (Enforces UNIQUE constraint on idempotency_key at DB level)
        │      │
        │      ├── 9. INSERT INTO postings (journal_entry_id, account_id, type, amount)
        │      │      VALUES (currval, 101, 'DEBIT', 100.00),
        │      │             (currval, 1,   'CREDIT', 100.00); -- House Vault Account
        │      │
        │      └── 10. COMMIT TRANSACTION (Flushes to PostgreSQL WAL)
        │
        ├── 11. Release Distributed Lock via Redis Lua Script
        │
        ├── 12. Redis SET idempotency:550e8400... "{status: 200, balance: 400.00}" EX 86400
        │
        ▼
[ Response Serialization ]
        │
        └── 13. Return HTTP 200 OK { newBalance: 400.00, transactionId: 9942 }
```

### 2.2 Step-by-Step Lifecycle of a Request Across Layers

1. **Ingress**: The client generates a UUIDv4 `Idempotency-Key` and transmits an HTTP POST.
2. **Fast-Filter Deduplication**: The Spring Boot interceptor executes an atomic `SET NX EX` in Redis. If a duplicate request arrives while the first is still executing, Redis returns `nil`, and the server immediately responds with `409 Conflict`, terminating execution before any DB resource is touched.
3. **Concurrency Serialization**: To prevent two *distinct* requests for the same user (e.g., Request A for Blackjack and Request B for Roulette) from racing in memory, a distributed lock is acquired on the `account_id`.
4. **Pessimistic Row Lock (`SELECT FOR UPDATE`)**: Inside the database transaction, PostgreSQL acquires a row-level write lock (`ExclusiveLock`). Any other transaction attempting to modify this user's balance is suspended in the database queue until this transaction commits or aborts.
5. **Double-Entry Journal Insertion**: A journal entry is written recording the exact movement of funds between the player and the house.
6. **Commit & Cache**: Upon successful database commit, the Redis lock is freed, and the final HTTP response payload is cached in Redis with a 24-hour TTL for instant replay in case of subsequent network drops.

---

## 3. Deep-Dive Technology Mechanics (How Tech X Solves Problem Y)

### 3.1 PostgreSQL MVCC & Pessimistic Locking (`SELECT FOR UPDATE`)

PostgreSQL utilizes **Multi-Version Concurrency Control (MVCC)**. When a row is updated, PostgreSQL does not overwrite the disk block in place; it writes a new version (tuple) with updated `xmin` and `xmax` transaction identifiers.

#### Why Read Committed Isolation + `SELECT FOR UPDATE` is Mandatory
In default `READ COMMITTED` isolation, a simple `SELECT balance FROM accounts WHERE id = 101` reads the latest committed snapshot. If Thread 1 and Thread 2 both read $100 simultaneously, both believe the user has sufficient funds.
By executing:
```sql
SELECT id, balance 
FROM accounts 
WHERE id = 101 
FOR UPDATE;
```
PostgreSQL executes the following internal mechanics:
1. It navigates the B-Tree index to find tuple pointer `(block_id, offset)`.
2. It sets the `HEAP_XMAX_EXCL_LOCK` flag on the row header.
3. If another transaction holds an exclusive lock on this row, the incoming transaction enters a sleeping wait queue registered in the Postgres Shared Memory Lock Table (`pg_locks`).
4. When Transaction 1 commits, Transaction 2 wakes up. Under `READ COMMITTED`, PostgreSQL re-reads the row to fetch the newly committed tuple. Transaction 2 now sees `balance = 0.00`, detects insufficient funds, and aborts cleanly.

#### Production Schema with Database Constraints
```sql
-- Core Accounts Table
CREATE TABLE accounts (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL UNIQUE,
    balance NUMERIC(18, 4) NOT NULL DEFAULT 0.0000,
    currency VARCHAR(3) NOT NULL DEFAULT 'USD',
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT NOW(),
    updated_at TIMESTAMP WITH TIME ZONE DEFAULT NOW(),
    -- Inviolable constraint: Balance can NEVER drop below zero
    CONSTRAINT chk_positive_balance CHECK (balance >= 0.0000)
);

-- Financial Journal (Header)
CREATE TABLE journal_entries (
    id BIGSERIAL PRIMARY KEY,
    idempotency_key VARCHAR(64) NOT NULL UNIQUE,
    reference_type VARCHAR(32) NOT NULL, -- 'GAME_SPIN', 'DEPOSIT', 'WITHDRAWAL'
    reference_id VARCHAR(64) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT NOW()
);

-- Financial Postings (Debits and Credits)
CREATE TABLE postings (
    id BIGSERIAL PRIMARY KEY,
    journal_entry_id BIGINT NOT NULL REFERENCES journal_entries(id) ON DELETE CASCADE,
    account_id BIGINT NOT NULL REFERENCES accounts(id),
    direction VARCHAR(6) NOT NULL CHECK (direction IN ('DEBIT', 'CREDIT')),
    amount NUMERIC(18, 4) NOT NULL CHECK (amount > 0.0000),
    created_at TIMESTAMP WITH TIME ZONE DEFAULT NOW()
);

-- Fast lookup indexes
CREATE INDEX idx_postings_account ON postings(account_id);
CREATE INDEX idx_journal_idempotency ON journal_entries(idempotency_key);
```

> **Why `NUMERIC(18, 4)` Instead of `FLOAT`?**
> PostgreSQL's `NUMERIC` type stores numbers as arbitrary-precision decimals in base-10,000 arrays. It performs exact arithmetic with zero floating-point roundoff errors, compliant with banking regulations.

---

### 3.2 Redis Atomic Primitives & Distributed Locking

PostgreSQL row locks work within a single database instance, but relying solely on the database creates massive connection contention. CasinoCore uses **Redis as an in-memory gatekeeper** to absorb 99% of duplicate and malicious requests before they reach the database connection pool.

#### Atomic Lock Acquisition with Random Token
```
SET lock:account:101 "uuid-worker-9a8b" NX PX 3000
```
* `NX`: Only set if key does NOT exist (guarantees mutual exclusion).
* `PX 3000`: Expire in 3,000 milliseconds (prevents deadlocks if the Spring Boot worker process crashes).
* Value `"uuid-worker-9a8b"`: A cryptographically unique worker token required for safe release.

#### Safe Lock Release via Lua Script
Never use a simple `DEL lock:account:101`. If a GC pause causes Worker A to hold the lock past the 3-second TTL, Worker B might acquire the lock. Worker A would then delete Worker B's lock!
To release safely, CasinoCore executes this **atomic Lua script**:

```lua
-- KEYS[1]: lock key (e.g., 'lock:account:101')
-- ARGV[1]: worker token (e.g., 'uuid-worker-9a8b')
if redis.call("get", KEYS[1]) == ARGV[1] then
    return redis.call("del", KEYS[1])
else
    return 0
end
```

---

### 3.3 Spring Boot Production Implementation

Below is the concrete implementation enhancing CasinoCore's `WalletService` to enforce complete financial integrity.

```java
package com.casino.core.service;

import com.casino.core.domain.Account;
import com.casino.core.domain.WalletTransaction;
import com.casino.core.exception.InsufficientFundsException;
import com.casino.core.repository.AccountRepository;
import com.casino.core.repository.WalletTransactionRepository;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Collections;
import java.util.UUID;

@Service
public class RobustWalletService {

    private final AccountRepository accountRepository;
    private final WalletTransactionRepository transactionRepository;
    private final StringRedisTemplate redisTemplate;

    private static final String UNLOCK_LUA_SCRIPT =
            "if redis.call('get', KEYS[1]) == ARGV[1] then " +
            "    return redis.call('del', KEYS[1]) " +
            "else " +
            "    return 0 " +
            "end";

    public RobustWalletService(AccountRepository accountRepository,
                               WalletTransactionRepository transactionRepository,
                               StringRedisTemplate redisTemplate) {
        this.accountRepository = accountRepository;
        this.transactionRepository = transactionRepository;
        this.redisTemplate = redisTemplate;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BigDecimal debitWithIntegrity(Long accountId, BigDecimal amount, String idempotencyKey) {
        String lockKey = "lock:account:" + accountId;
        String lockValue = UUID.randomUUID().toString();
        
        // 1. Acquire Redis Distributed Lock with 3000ms TTL
        Boolean acquired = redisTemplate.opsForValue()
                .setIfAbsent(lockKey, lockValue, Duration.ofMillis(3000));
        
        if (Boolean.FALSE.equals(acquired)) {
            throw new IllegalStateException("Account is currently locked by a concurrent action. Retry shortly.");
        }

        try {
            // 2. Fetch row with Pessimistic Lock (SELECT ... FOR UPDATE)
            Account account = accountRepository.findByIdForUpdate(accountId)
                    .orElseThrow(() -> new IllegalArgumentException("Account not found: " + accountId));

            // 3. Strict business validation
            if (account.getBalance().compareTo(amount) < 0) {
                throw new InsufficientFundsException("Insufficient funds. Required: " + amount + ", Available: " + account.getBalance());
            }

            // 4. State mutation
            BigDecimal newBalance = account.getBalance().subtract(amount);
            account.setBalance(newBalance);
            accountRepository.save(account);

            // 5. Immutable transaction recording
            WalletTransaction tx = new WalletTransaction();
            tx.setAccount(account);
            tx.setAmount(amount.negate());
            tx.setType("DEBIT");
            tx.setIdempotencyKey(idempotencyKey);
            transactionRepository.save(tx);

            return newBalance;

        } finally {
            // 6. Safe Lock Release via Lua Script
            DefaultRedisScript<Long> script = new DefaultRedisScript<>(UNLOCK_LUA_SCRIPT, Long.class);
            redisTemplate.execute(script, Collections.singletonList(lockKey), lockValue);
        }
    }
}
```

Repository interface with Spring Data JPA pessimistic lock definition:
```java
package com.casino.core.repository;

import com.casino.core.domain.Account;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface AccountRepository extends JpaRepository<Account, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM Account a WHERE a.id = :id")
    Optional<Account> findByIdForUpdate(@Param("id") Long id);
}
```

---

## 4. Edge Cases, Failure Modes & Self-Healing

### 4.1 Client Disconnects Mid-Spin (The Orphaned Transaction)
* **The Failure**: The client initiates a spin. The server acquires the lock, debits $50, generates a winning outcome of $200, updates the balance to $250, and commits the transaction. However, the client's cellular connection drops before receiving the response.
* **The Self-Healing Mechanism**:
  1. The client's mobile app detects connection loss and reconnects after 3 seconds.
  2. The mobile app re-sends the exact same request with the exact same `Idempotency-Key`.
  3. The API Gateway interceptor finds the key in Redis with status `COMPLETED` and the cached JSON payload:
     ```json
     { "outcome": "WIN", "payout": 200.00, "balance": 250.00, "roundId": "rnd_88291" }
     ```
  4. The gateway immediately returns this cached response. No database transaction is executed; no second debit occurs. The user sees their winnings instantly.

### 4.2 Database Connection Pool (HikariCP) Exhaustion
* **The Failure**: Under sudden traffic spikes, 500 threads attempt to acquire database connections simultaneously. HikariCP runs out of connections, throwing `ConnectionTimeoutException: Connection is not available, request timed out after 30000ms`.
* **The Solution & Protection**:
  * **Tight Connection Timeouts**: Set `spring.datasource.hikari.connection-timeout = 250` (fail fast in 250ms rather than hanging for 30s).
  * **Short Critical Sections**: Keep `@Transactional` methods tiny. Never perform HTTP calls, email sending, or heavy serialization inside the database transaction.
  * **Fast Ingress Shedding**: The Redis idempotency check rejects 40% of duplicate click-spamming requests before they can request a JDBC connection.

### 4.3 Redis Crash / Network Split-Brain
* **The Failure**: The Redis Sentinel leader crashes or becomes network-isolated during a lock check.
* **The Solution**: 
  * CasinoCore uses a **fail-safe degradation pattern**. If Redis is unreachable, the system falls back directly to the PostgreSQL database.
  * Because PostgreSQL enforces `SELECT FOR UPDATE` and a `UNIQUE (idempotency_key)` constraint on `journal_entries`, the database is mathematically incapable of double-spending, even if Redis is completely offline. The database serves as the unbreakable source of truth, trading higher latency for absolute consistency.

---

## 5. System Design Interview Guide

### 5.1 How to Pitch and Defend This Architecture
When an interviewer asks: *"How do you design a payment or betting system to guarantee zero double-spends and handle 10,000 concurrent actions?"*, use the **Layered Invariant Defense** pitch:

1. **Start with the Axiom**: State clearly that you never rely on a single mechanism. You design defense-in-depth across the Client, In-Memory Tier, DB Engine, and Ledger Schema.
2. **Explain the Split-Second Race Window**: Explain how Redis `SET NX PX` provides a fast distributed lock to reject concurrent requests at the network edge with sub-millisecond response times.
3. **Defend Database Serialization**: Explain why optimistic locking (`@Version`) is inefficient under high contention (it produces high rollback/retry churn) and why **pessimistic row locking (`SELECT FOR UPDATE`)** in PostgreSQL guarantees sequential, deterministic execution for wallet balances.
4. **Anchor in Double-Entry Accounting**: Emphasize that balances are not just a mutable number; they are backed by an immutable ledger table where every debit has an equal credit.

### 5.2 Critical Engineering Trade-offs

| Architectural Decision | Alternative Considered | Why CasinoCore Chose This Approach | Trade-off Accepted |
| :--- | :--- | :--- | :--- |
| **Pessimistic Locking (`SELECT FOR UPDATE`)** | Optimistic Locking (`@Version` / CAS) | High contention causes optimistic locking to throw frequent `OptimisticLockException` and requires retry storms. Pessimistic locking queues requests cleanly. | Higher database connection holding time per transaction (~10ms vs ~2ms). |
| **Two-Tier Locking (Redis + Postgres)** | Postgres Only | Protects PostgreSQL connection pool from spam clicks, bots, and network retries. | Added infrastructure dependency on Redis cluster. |
| **Immutable Double-Entry Ledger** | Single Balance Column Update | Regulatory auditability, zero balance drift, forensic traceability of every cent. | Higher storage write volume (~4 rows inserted per round). |
| **Fixed Decimals (`NUMERIC(18,4)`)** | `FLOAT` / `DOUBLE` | Absolute zero precision loss over millions of transactions. | Slightly higher CPU overhead for arbitrary-precision math. |

### 5.3 Key Metrics & SLIs/SLOs to Defend

* **Financial Discrepancy Rate (SLO: 0.00%)**: Periodic reconciliation job compares $\sum \text{Postings}$ against `accounts.balance`. Any non-zero variance triggers an immediate P0 alert.
* **Wallet Debit Latency (p99 < 35ms)**: Total execution time of the `/wallet/debit` endpoint.
* **Idempotency Cache Hit Ratio (> 12%)**: High hit ratios indicate successful filtering of dropped network packets and user double-clicks.
* **Deadlock Frequency (< 0.001%)**: Monitored via `pg_stat_database.deadlocks`. Deadlocks are eliminated by enforcing strict alphabetical sorting of account IDs when locking multiple accounts in a single transaction.

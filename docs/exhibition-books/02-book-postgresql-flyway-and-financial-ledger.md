# Book 2: Zero to Hero — PostgreSQL 16, Flyway Migrations, and the Financial Ledger

> **Audience:** Anyone starting from *"I know nothing about databases"* all the way to a senior engineer who can architect an ACID-compliant, deadlock-free, idempotent financial ledger on PostgreSQL 16.  
> **Ground Truth:** Every table, column, constraint, JPA entity, repository query, and bug in this book is taken directly from the **CasinoCore** codebase.

---

## Table of Contents

1. [Part I: Zero-to-Hero Database Foundations](#part-i-zero-to-hero-database-foundations)
2. [Part II: Schema Evolution with Flyway & `ddl-auto=validate`](#part-ii-schema-evolution-with-flyway--ddl-autovalidate)
3. [Part III: Precision Money & the Financial Ledger](#part-iii-precision-money--the-financial-ledger)
4. [Part IV: Concurrency, Pessimistic Locking & Idempotency](#part-iv-concurrency-pessimistic-locking--idempotency)
5. [Part V: Algorithms & Core Engineering Concepts Learned](#part-v-algorithms--core-engineering-concepts-learned)
6. [Part VI: Real Challenges, Mistakes & Fixes in CasinoCore](#part-vi-real-challenges-mistakes--fixes-in-casinocore)
7. [Part VII: Build-It-Alone Blueprint](#part-vii-build-it-alone-blueprint)

---

## Part I: Zero-to-Hero Database Foundations

### 1.1 Why Files & Spreadsheets Fail

Imagine storing player balances in a JSON file or CSV on disk. If two players place bets at the exact same millisecond:
1. Thread A reads `balance = 10000`.
2. Thread B reads `balance = 10000`.
3. Thread A writes `balance = 9900`.
4. Thread B writes `balance = 9500`—**overwriting Thread A's update**.

Even worse, if the server loses power mid-write, the file is half-written and corrupted. A **Relational Database Management System (RDBMS)** like **PostgreSQL 16** solves this by owning disk storage, memory buffers, locks, and crash recovery.

### 1.2 Tables, Keys, Constraints, and ACID

In PostgreSQL, data lives in **tables** (rows and typed columns):
- **Primary Key (`PRIMARY KEY`)**: Uniquely identifies every row. CasinoCore uses `UUID NOT NULL PRIMARY KEY` across all 10 tables in `src/main/resources/db/migration/V1__init.sql`.
- **Foreign Key (`REFERENCES accounts(id)`)**: Enforces referential integrity at the storage engine level—PostgreSQL physically rejects any `wallet_transactions` row whose `account_id` does not exist in `accounts`.
- **Unique Constraint (`UNIQUE`)**: Prevents duplicate values, e.g., `CONSTRAINT uq_wallet_tx_account_idempotency UNIQUE (account_id, idempotency_key)`.
- **Indexes (`CREATE INDEX`)**: B-Tree structures that turn full-table scans ($O(N)$) into logarithmic lookups ($O(\log N)$), such as `idx_game_seeds_account_created` and `idx_blackjack_rounds_account_state`.

Every transaction in PostgreSQL guarantees **ACID**:
1. **Atomicity**: All writes inside `@Transactional` succeed together or roll back together (e.g., creating an `Account` and its `INITIAL_GRANT` `WalletTransaction` in `SessionService`).
2. **Consistency**: Foreign keys, `NOT NULL`, and `UNIQUE` constraints are never violated before or after a commit.
3. **Isolation**: Concurrent transactions cannot observe each other's uncommitted intermediate state.
4. **Durability**: Once committed, data is flushed to the **Write-Ahead Log (WAL)** via `fsync()` and survives power loss.

### 1.3 JDBC, JPA, and Hibernate

How does Java talk to PostgreSQL?
1. **JDBC (`org.postgresql:postgresql`)**: The low-level driver that opens TCP connections to `jdbc:postgresql://localhost:5432/casinocore` (pooled by HikariCP).
2. **JPA (Jakarta Persistence API)**: A standard set of Java annotations (`@Entity`, `@Table`, `@Id`, `@Column`, `@ManyToOne`, `@JoinColumn`) that describe how Java classes map to SQL tables.
3. **Hibernate**: The ORM (Object-Relational Mapping) engine inside `spring-boot-starter-data-jpa` that translates JPA entities and Spring Data `@Repository` interfaces into parameterized SQL queries.

---

## Part II: Schema Evolution with Flyway & `ddl-auto=validate`

### 2.1 Why `ddl-auto=update` Is Dangerous

Hibernate has a setting `spring.jpa.hibernate.ddl-auto`:
- `update` / `create-drop`: Hibernate guesses `ALTER TABLE` statements at startup. In production, a renamed Java field can silently create a new nullable column, drop data, or lock a multi-million-row table.
- **`validate`** (used in **both** `application.properties` and `application-prod.properties`): Hibernate is **strictly read-only** regarding schema DDL. At startup, it inspects every `@Entity` and verifies that every table, column, and type in PostgreSQL matches. If anything is missing or mismatched, the app refuses to boot!

### 2.2 How Flyway Works

**Flyway** (`flyway-core` + `flyway-database-postgresql`) runs **before** Hibernate validates the schema:
1. Flyway checks a metadata table (`flyway_schema_history`) in PostgreSQL.
2. It scans `src/main/resources/db/migration/` for versioned SQL files (`V1__...`, `V2__...`) in strict numerical order.
3. Any unapplied migration runs inside a transaction and is recorded with a SHA-256 checksum. Editing an already-applied migration fails checksum verification.
4. In `application.properties` (local dev), `spring.flyway.baseline-on-migrate=true` helps existing local DBs adopt Flyway; in `application-prod.properties`, `spring.flyway.baseline-on-migrate=false` enforces a clean, auditable migration history from `V1`.

### 2.3 CasinoCore's Migrations (`V1` and `V2`)

- **`V1__init.sql`**: Creates all 10 baseline tables matching the 10 JPA entities:
  1. `accounts` (`id UUID`, `created_at TIMESTAMPTZ`)
  2. `wallet_transactions` (`id`, `account_id`, `amount NUMERIC(19, 4)`, `transaction_type`, `idempotency_key`, `game_type`, `round_id`, `created_at`, `CONSTRAINT uq_wallet_tx_account_idempotency UNIQUE (account_id, idempotency_key)`)
  3. `game_seeds` (provably fair server/client seeds, `nonce`, `status`, `idx_game_seeds_account_created`)
  4. `dice_bets` (`uq_dice_bets_seed_nonce`, `uq_dice_bets_account_idempotency`)
  5. `blackjack_rounds` (deck/hand state, `version` for optimistic locking, `uq_blackjack_rounds_seed_nonce`, `uq_blackjack_rounds_account_idempotency`)
  6. `outbox_events` (transactional outbox for RabbitMQ publishing)
  7. `processed_events` (`uq_processed_events_group_event` for idempotent consumers)
  8. `audit_logs`
  9. `player_stats` (`uq_player_stats_account_game`)
  10. `dead_letter_events`
- **`V2__blackjack_split_columns.sql`**: Forward-only schema evolution adding Blackjack split-hand support without touching `V1`:
  ```sql
  ALTER TABLE blackjack_rounds
      ADD COLUMN IF NOT EXISTS split BOOLEAN NOT NULL DEFAULT FALSE,
      ADD COLUMN IF NOT EXISTS split_doubled BOOLEAN NOT NULL DEFAULT FALSE,
      ADD COLUMN IF NOT EXISTS active_hand_index INTEGER NOT NULL DEFAULT 0,
      ADD COLUMN IF NOT EXISTS split_player_cards VARCHAR(256) NOT NULL DEFAULT '';
  ```

---

## Part III: Precision Money & the Financial Ledger

### 3.1 `BigDecimal` vs `double` / `float`

Never store money in `double` or `float`. IEEE 754 binary floating-point cannot represent base-10 fractions like `0.1` or `0.01` exactly (`0.1 + 0.2 == 0.30000000000000004`). Over thousands of bets, rounding drift creates phantom pennies or missing funds.

CasinoCore uses **`java.math.BigDecimal`** in Java mapped to **`NUMERIC(19, 4)`** in PostgreSQL (`WalletTransaction.java`):
```java
@Column(nullable = false, precision = 19, scale = 4)
private BigDecimal amount;
```
- `precision = 19`: Up to 19 total significant digits.
- `scale = 4`: Exactly 4 decimal places (sub-cent precision for multipliers and house edge math).

### 3.2 Append-Only Ledger & Derived Balances (vs Mutable `balance` Columns)

Look at `src/main/java/com/casino/core/domain/Account.java`:
```java
@Entity
@Table(name = "accounts")
public class Account {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private Instant createdAt;
}
```
Notice what is **missing**: there is **no `balance` column** on `Account`!

Instead, CasinoCore uses an **append-only ledger** (`wallet_transactions`):
1. **Account Creation (`SessionService.java`):**
   When a player starts a session, `SessionService.createSessionAccount()` saves a new `Account` and immediately appends the first `WalletTransaction` with `INITIAL_GRANT` (`10000.00`) and `idempotencyKey = "initial-grant-" + savedAccount.getId()`.
2. **Balance Derivation (`WalletTransactionRepository.java`):**
   A player's balance is the mathematical sum of all their immutable ledger rows:
   ```java
   @Query("SELECT COALESCE(SUM(t.amount), 0.0) FROM WalletTransaction t WHERE t.account.id = :accountId")
   BigDecimal getBalanceForAccount(@Param("accountId") UUID accountId);
   ```
3. **Mutations (`WalletService.java`):**
   `BET` and `WITHDRAWAL` amounts are negated (`amount = amount.negate()`). `WalletService` verifies `currentBalance.add(amount).compareTo(BigDecimal.ZERO) >= 0` (throwing `InsufficientFundsException` otherwise) and **inserts a new row**—never updating or deleting past rows.
4. **Relationship to Double-Entry Bookkeeping (`lessons/postgresql-ledger.md`):**
   In full multi-account double-entry bookkeeping, every transaction writes balanced debit/credit rows across Asset, Liability, Equity, Revenue, and Expense accounts ($\sum \text{Debits} - \sum \text{Credits} = 0$). CasinoCore's `wallet_transactions` implements the **player liability sub-ledger** as an immutable append-only log, paired with `dice_bets`, `blackjack_rounds`, and `outbox_events` / `audit_logs` for full round-by-round reconciliation.

### 3.3 PostgreSQL Engine Internals (MVCC & WAL)

- **MVCC (Multi-Version Concurrency Control):** PostgreSQL never overwrites a row tuple in place. Each tuple stores `xmin` (creating transaction ID) and `xmax` (deleting/superseding transaction ID). Readers never block writers, and writers never block readers. Because `wallet_transactions` is **append-only** (no `UPDATE` or `DELETE`), it generates zero dead tuples and minimal `VACUUM` bloat.
- **Write-Ahead Logging (WAL):** Before dirtying 8KB data pages in `shared_buffers`, PostgreSQL appends the change sequentially to the WAL and calls `fsync()` on commit. If power fails, crash recovery replays the WAL from the last checkpoint LSN.

---

## Part IV: Concurrency, Pessimistic Locking & Idempotency

### 4.1 The Race Condition Under `READ COMMITTED`

PostgreSQL's default isolation level is `READ COMMITTED`. Without locking, two concurrent `POST /api/wallet/transactions` calls for a $6,000 bet on a $10,000 balance would:
1. Both call `getBalanceForAccount(accountId)` and both see `10000.00`.
2. Both pass `10000.00 - 6000.00 >= 0`.
3. Both insert `-6000.00`, leaving the player at **`-2000.00`**!

### 4.2 Pessimistic Row Locking (`PESSIMISTIC_WRITE` / `SELECT ... FOR UPDATE`)

CasinoCore prevents this in `AccountRepository.java`:
```java
@Lock(LockModeType.PESSIMISTIC_WRITE)
@Query("SELECT a FROM Account a WHERE a.id = :id")
Optional<Account> findByIdForUpdate(@Param("id") UUID id);
```
Inside `WalletService.processTransaction(...)` (`@Transactional`):
1. `accountRepository.findByIdForUpdate(accountId)` emits `SELECT ... FROM accounts WHERE id = ? FOR UPDATE`.
2. PostgreSQL acquires a **row-level exclusive lock** on that single `accounts` row.
3. Transaction 2 targeting the **same** `accountId` blocks at `findByIdForUpdate` until Transaction 1 commits or rolls back—while transactions for *other* players run completely in parallel.
4. Once Transaction 1 commits, Transaction 2 wakes up, calls `getBalanceForAccount(accountId)`, observes the updated `4000.00` balance, and cleanly throws `InsufficientFundsException`.

### 4.3 Deadlock-Free Global Lock Ordering

What if an operation must lock **two** accounts (e.g., player-to-player or player-to-house transfer)?
- If Tx 1 locks `Account A` then waits for `Account B`, while Tx 2 locks `Account B` then waits for `Account A`, neither can proceed—a **deadlock**. PostgreSQL's deadlock detector wakes up after `deadlock_timeout` (default 1s) and aborts one transaction.
- **The Algorithm (Global Lock Ordering):** Always acquire row locks in a strict canonical order—for example, sorting by `UUID` (`id1.compareTo(id2) < 0 ? lock(id1), lock(id2) : lock(id2), lock(id1)`), and always locking the parent `Account` row *before* inserting child `WalletTransaction` rows. A total ordering makes circular wait mathematically impossible.

### 4.4 Two-Layer Idempotency Key Deduplication

Network timeouts cause clients to retry `POST /api/wallet/transactions` with the same `Idempotency-Key`. CasinoCore enforces idempotency at **two** layers:
1. **Layer 1 — Redis Edge Lock & Replay (`WalletController.java`):**
   - Checks `idempotency:wallet:<accountId>:<key>`. If present, immediately replays `200 OK` with the cached `BigDecimal` balance.
   - Otherwise calls `redisTemplate.opsForValue().setIfAbsent("lock:wallet:" + accountId + ":" + key, "PENDING", Duration.ofMinutes(1))`. If `false` (another request is currently in flight), returns `409 Conflict`.
   - On success, caches the new balance for 24 hours.
2. **Layer 2 — PostgreSQL Unique B-Tree Constraint (`V1__init.sql` & `WalletTransaction.java`):**
   - Notice `WalletController` wraps Redis calls in `try/catch` and logs a warning on failure—so a Redis outage does **not** halt transactions.
   - If Redis fails or a race slips through, PostgreSQL's `CONSTRAINT uq_wallet_tx_account_idempotency UNIQUE (account_id, idempotency_key)` acts as the unbreakable final guard, rejecting the duplicate `INSERT` at the B-Tree index level.

---

## Part V: Algorithms & Core Engineering Concepts Learned

1. **Append-Only Ledger & Derived Balance Summation** (`WalletTransaction` + `COALESCE(SUM(t.amount), 0.0)`) — eliminates lost-update anomalies and preserves full audit history.
2. **Pessimistic Row-Level Locking (`SELECT ... FOR UPDATE`)** (`AccountRepository.findByIdForUpdate`) — serializes concurrent balance mutations per account under `READ COMMITTED`.
3. **Global Lock Ordering** — prevents deadlocks in multi-row locking by acquiring locks in canonical `UUID` order.
4. **Two-Tier Idempotency Key Deduplication** — combines fast Redis `SET NX` + 24h response caching with PostgreSQL `UNIQUE (account_id, idempotency_key)` B-Tree enforcement.
5. **Fixed-Point Base-10 Arithmetic (`BigDecimal` / `NUMERIC(19, 4)`)** — prevents IEEE 754 floating-point drift.
6. **Forward-Only Versioned Migrations (`Flyway` + `ddl-auto=validate`)** — guarantees schema parity between JPA entities and PostgreSQL in every environment.

---

## Part VI: Real Challenges, Mistakes & Fixes in CasinoCore

1. **`10000.00` Initial Grant vs Balance Derivation:**
   - *Challenge:* How to give every new session `10000.00` without adding a mutable `balance` column on `Account`?
   - *Fix:* `SessionService.createSessionAccount()` inserts an `Account` and a `WalletTransaction` (`transactionType = "INITIAL_GRANT"`, `amount = 10000.00`, `idempotencyKey = "initial-grant-" + savedAccount.getId()`) inside one `@Transactional` boundary.
2. **`@NoArgsConstructor` Duplicate Constructor on `WalletTransaction` & `GameSeed`:**
   - *Challenge:* Both entities had Lombok `@NoArgsConstructor` alongside an explicit no-arg constructor (`public WalletTransaction() {}` / `public GameSeed() {}`), breaking JDK 17 CI compilation.
   - *Fix:* Removed `@NoArgsConstructor` from both classes so JPA's required no-arg constructor exists exactly once.
3. **PostgreSQL `DataIntegrityViolationException` (`400`) vs Redis Lock (`409`):**
   - *Challenge:* When Redis catches an in-flight duplicate, `WalletController` returns `409 Conflict`. When a duplicate hits PostgreSQL's `uq_wallet_tx_account_idempotency` constraint directly, Spring translates it to `DataIntegrityViolationException`, which `GlobalExceptionHandler` maps to `400 Bad Request` ("Request violates data integrity or duplicate constraint").
4. **`ddl-auto=validate` Catching Schema Drift:**
   - *Challenge:* Adding split-hand fields to the Blackjack entity would crash startup under `ddl-auto=validate` unless PostgreSQL had those columns.
   - *Fix:* Added `V2__blackjack_split_columns.sql` (`ALTER TABLE blackjack_rounds ADD COLUMN IF NOT EXISTS ...`) so Flyway applies the DDL before Hibernate validates.

---

## Part VII: Build-It-Alone Blueprint

Follow these steps to rebuild CasinoCore's PostgreSQL, Flyway, and Financial Ledger layer from scratch:

1. **Start PostgreSQL 16:**
   - Run `postgres:16-alpine` on port `5432` with database `casinocore`, user `casino`, password `casino`.
2. **Write Flyway Migrations:**
   - Create `src/main/resources/db/migration/V1__init.sql` with `accounts` (`id UUID PRIMARY KEY`, `created_at TIMESTAMPTZ`) and `wallet_transactions` (`id UUID PRIMARY KEY`, `account_id UUID REFERENCES accounts(id)`, `amount NUMERIC(19, 4)`, `transaction_type`, `idempotency_key`, `game_type`, `round_id`, `created_at`, `CONSTRAINT uq_wallet_tx_account_idempotency UNIQUE (account_id, idempotency_key)`).
   - Add `V2__...sql` for any subsequent `ALTER TABLE` changes—never edit `V1` after it has been applied.
3. **Configure `application.properties` & `application-prod.properties`:**
   - Set `spring.jpa.hibernate.ddl-auto=validate` and `spring.flyway.enabled=true` (`baseline-on-migrate=false` in prod).
4. **Create JPA Entities:**
   - `Account` (`@Entity`, `@Table(name = "accounts")`, `UUID` `@Id`, `@CreationTimestamp` `createdAt`, no `balance` field).
   - `WalletTransaction` (`@Entity`, `@Table(name = "wallet_transactions", uniqueConstraints = ...)`, `@ManyToOne` `Account`, `BigDecimal` with `precision = 19, scale = 4`, single explicit no-arg constructor).
5. **Create Spring Data Repositories:**
   - `AccountRepository` with `@Lock(LockModeType.PESSIMISTIC_WRITE)` on `findByIdForUpdate(UUID id)`.
   - `WalletTransactionRepository` with `@Query("SELECT COALESCE(SUM(t.amount), 0.0) FROM WalletTransaction t WHERE t.account.id = :accountId")`.
6. **Implement Transactional Services:**
   - `SessionService.createSessionAccount()` (`@Transactional`): saves `Account` + `INITIAL_GRANT` (`10000.00`).
   - `WalletService.processTransaction(...)` (`@Transactional`): negates `BET`/`WITHDRAWAL`, calls `findByIdForUpdate(accountId)`, computes `getBalanceForAccount(accountId)`, guards against negative balance (`InsufficientFundsException`), and saves the new `WalletTransaction`.
7. **Verify Concurrency:**
   - Write an integration test firing parallel threads against `processTransaction` for the same `accountId` and assert that total debits never exceed `10000.00` and duplicate `idempotencyKey` inserts are rejected.

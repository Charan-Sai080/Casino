# PostgreSQL & Double-Entry Financial Ledger Architecture

## 1. Introduction
### What is this tool/concept?
**PostgreSQL** is an advanced, enterprise-grade open-source object-relational database management system (RDBMS) renowned for its rigorous adherence to SQL standards, data integrity, extensible type system, and robust multi-version concurrency control (MVCC). 

A **Double-Entry Financial Ledger** is an architectural pattern and accounting standard where money is never created or destroyed out of thin air—it only moves between accounts. Instead of maintaining a single, mutable `balance` number on a user table that gets overwritten (`UPDATE users SET balance = balance - 100`), every financial action generates two or more immutable ledger entries (equal debits and credits) whose mathematical sum always equals zero:
$$\sum \text{Debits} - \sum \text{Credits} = 0$$

### A simple, intuitive analogy for how it works
Imagine a physical casino vault and a teller window:
* **Naive Mutable Balance**: The teller uses a pencil and eraser on a sticky note labeled "Alice: $500". Alice bets $50, the teller erases $500 and writes $450. If the teller drops the sticky note, misreads the pencil mark, or two tellers grab the pencil at the same second, Alice's money vanishes or duplicates, and no auditor can ever prove what happened.
* **Double-Entry Ledger**: The teller operates a stone-engraved book. When Alice deposits $100, the teller writes: `Debit: Casino Vault Cash Account +$100`, `Credit: Alice Player Liability Account +$100`. When Alice bets $50 on Blackjack and loses to the House: `Debit: Alice Player Liability Account -$50`, `Credit: Casino House Revenue Account +$50`. The stone book is append-only. To calculate Alice's balance, you read the ledger entries or verified balance snapshots. Every single penny in the casino is balanced against a counterparty account.

### Where does it fit in the modern tech stack?
PostgreSQL serves as the **Single Source of Truth (SSOT)** for transactional, mission-critical persistence. In CasinoCore:
* **API / Application Layer (Spring Boot)** processes bet and payout requests.
* **In-Memory Cache & Distributed Lock (Redis)** handles millisecond rate-limiting and session locks.
* **PostgreSQL** guarantees the ACID persistence of user identity, financial transactions, and immutable audit logs. It sits behind connection poolers (HikariCP / PgBouncer) and enforces strict relational foreign keys, unique constraints, and check constraints at the storage engine level.

```
[ Spring Boot Instances ]
         │ (JDBC / HikariCP Pool)
         ▼
[ PostgreSQL Engine ] ──► Write-Ahead Log (WAL) ──► SSD / NVMe Storage
         │
         ├── Accounts Table (Assets, Liabilities, Equity, Revenue, Expense)
         ├── Journal Transactions Table (Atomic grouping of entries)
         └── Ledger Entries Table (Immutable Debits and Credits)
```

---

## 2. Why We Use It
### What problem does this solve?
1. **The Phantom Money Bug & Race Conditions**: In high-concurrency iGaming systems, millions of bets, payouts, and deposit webhooks execute simultaneously. A mutable `UPDATE wallet SET balance = balance + 10` is vulnerable to lost updates, phantom reads, and arithmetic drift.
2. **Untraceable Audit Failures**: If an auditor or regulator asks: *"Why does player X have $1,420 at 14:02:11 UTC?"*, a mutable column cannot answer the question. You cannot reconstruct past balance states without historical event logs.
3. **Data Corruption & Partial Failures**: If a player loses a bet, but the server crashes midway through debiting the player and crediting the casino house rake, naive updates leave financial records desynchronized. Double-entry bookkeeping guarantees balance conservation via transactional atomicity.

### What did engineers do before this existed?
* **Single Balance Column with Application Locks**: Early web systems maintained a single `balance NUMERIC` column in a `users` table and tried to synchronize balance adjustments in application memory (`synchronized` in Java or distributed locks). If an unhandled exception occurred after balance deduction, funds were permanently lost.
* **Custom File Logs & Reconciliation Cron Jobs**: Nightly batch scripts parsed server log files to attempt retro-active reconciliation against the database. If discrepancies were identified, engineers wrote manual SQL balance patches directly into production.

### What are the primary benefits for a business or engineering team?
* **Zero Discrepancy Financial Integrity**: Debits and credits are enforced by database check constraints and composite transactions. If a transaction doesn't balance, the database rejects the write.
* **Full Auditability & Regulatory Compliance**: Conforms directly to regulatory gaming licenses (MGA, UKGC, Curacao) and financial audit standards (GAAP, IFRS, SOC 1/2). Every milligram of financial history is preserved forever.
* **Time-Travel Balance Reconstruction**: A player's balance at any historical millisecond can be derived deterministically by computing the cumulative sum of ledger rows up to that timestamp.

---

## 3. How It Works Internally
### High-level architecture (core engine, protocols, data structures)
PostgreSQL utilizes a process-based model (`postgres` postmaster spawns a dedicated backend process per client connection). 

```
Client Query ──► Parser ──► Rewriter ──► Planner/Optimizer ──► Executor
                                                                  │
                                      ┌───────────────────────────┴────────────────────────┐
                                      ▼                                                    ▼
                               Shared Buffer Pool                                  Write-Ahead Log (WAL)
                               (In-Memory Pages)                                   (Sequential Disk Append)
                                      │                                                    │
                                      ▼                                                    ▼
                                 Data Files                                           WAL Files
                              (8KB Page Blocks)                                      (16MB Segments)
```

The database organizes data into **Pages** (blocks of 8KB by default on disk and in the `shared_buffers` memory pool). 
For the ledger architecture, CasinoCore implements three core relational entities:
1. `accounts`: Holds account IDs, classifications (`ASSET`, `LIABILITY`, `EQUITY`, `REVENUE`, `EXPENSE`), and currency codes.
2. `journal_transactions`: Represents a logical business event (e.g., `BET_PLACED`, `BET_WON`, `DEPOSIT_CRYPTO`) with an idempotency key and timestamp.
3. `ledger_entries`: Represents atomic entries. Debits are positive amounts; credits are negative amounts (or stored with explicit debit/credit direction flags).

#### Production DDL Schema for CasinoCore Double-Entry Ledger
```sql
CREATE TYPE account_type AS ENUM ('ASSET', 'LIABILITY', 'EQUITY', 'REVENUE', 'EXPENSE');

CREATE TABLE accounts (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NULL, -- NULL for internal casino operational accounts
    account_type account_type NOT NULL,
    currency VARCHAR(10) NOT NULL DEFAULT 'USD',
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE journal_transactions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    idempotency_key VARCHAR(128) NOT NULL UNIQUE,
    description TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE ledger_entries (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    transaction_id UUID NOT NULL REFERENCES journal_transactions(id) ON DELETE RESTRICT,
    account_id UUID NOT NULL REFERENCES accounts(id) ON DELETE RESTRICT,
    amount NUMERIC(18, 4) NOT NULL, -- positive = DEBIT, negative = CREDIT
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- Index for instant historical balance summation
CREATE INDEX idx_ledger_entries_account_created 
ON ledger_entries (account_id, created_at DESC);
```

### Key concepts and vocabulary
* **ACID Guarantees**:
  * **Atomicity**: Either all ledger entries in a journal transaction succeed, or none do.
  * **Consistency**: Constraints (`NOT NULL`, Foreign Keys, Check Constraints, Account Type invariants) are satisfied before and after every commit.
  * **Isolation**: Concurrent transactions cannot observe each other's uncommitted intermediate states.
  * **Durability**: Once a transaction commits, its ledger records survive power outages or operating system crashes.
* **MVCC (Multi-Version Concurrency Control)**: PostgreSQL never mutates table rows in place. When a row is modified or deleted, a new version of the row tuple is created with metadata headers: `xmin` (the creating transaction ID) and `xmax` (the deleting/superseding transaction ID). Readers do not lock writers, and writers do not lock readers.
* **Transaction Isolation Levels**:
  * `READ COMMITTED` (PostgreSQL default): Statements only see data committed before the individual statement began. Subject to non-repeatable reads and race conditions if balances are read and subsequently updated without locking.
  * `REPEATABLE READ`: Guarantees that all reads within the transaction observe the exact snapshot taken at the start of the first non-transaction-control query. If two concurrent transactions attempt to update the same row, the second one throws a serialization error (`ERROR: could not serialize access due to concurrent update`).
  * `SERIALIZABLE`: The strictest ANSI SQL level. Uses Serializable Snapshot Isolation (SSI) by tracking read-write conflicts (SIREAD locks) to guarantee that the concurrent execution is equivalent to some serial order.

### Underlying OS, network, or engine mechanics it relies on
* **Write-Ahead Logging (WAL)**:
  Before any 8KB data page in memory (`shared_buffers`) is marked dirty and written to data files on disk, the exact delta operation is serialized sequentially to the WAL buffer and flushed to disk using the operating system's `fsync()` syscall. If the database crashes mid-operation, PostgreSQL restarts in recovery mode, scans the WAL from the last checkpoint, and replays unapplied changes (REDO) while undoing uncommitted transactions (UNDO).
* **Page-Level Storage & Tuple Structure**:
  Each table is split into 8KB disk blocks. Inside an 8KB block:
  * Page Header (24 bytes): contains LSN (Log Sequence Number) and free space pointers.
  * Line Pointers (ItemId): small index pointers pointing to the bottom of the page.
  * Free space: expands downwards.
  * Tuple Storage: grows upwards from the bottom of the page. Each tuple contains `xmin`, `xmax`, bitmasks, and column values.
* **TOAST (The Oversized-Attribute Storage Technique)**:
  Columns exceeding 2KB (large JSON payloads, crash game seeds) are compressed and stored out-of-line in separate physical storage tables to keep primary 8KB table pages compact.

---

## 4. Real-Life Scenarios & Behaviors
### Scenario A: Local Development
* **Setup**: Run PostgreSQL 16 via Docker Compose with mounted volumes and persistent data directories:
```yaml
services:
  postgres:
    image: postgres:16-alpine
    container_name: casinocore-db
    environment:
      POSTGRES_DB: casinocore
      POSTGRES_USER: casino_admin
      POSTGRES_PASSWORD: local_secret_password
    ports:
      - "5432:5432"
    command: ["postgres", "-c", "log_statement=all", "-c", "shared_buffers=256MB"]
```
* **Debugging**: Developers inspect active locks and blocking transactions using `pg_stat_activity`:
```sql
SELECT pid, usename, query, state, wait_event_type, wait_event 
FROM pg_stat_activity 
WHERE state != 'idle';
```
* **Schema Evolution**: Flyway or Liquibase manages migrations located in `src/main/resources/db/migration/V1__init_ledger.sql`.

### Scenario B: CI/CD & Testing
* **Testcontainers Integration**: Instead of running H2 (which lacks PostgreSQL MVCC semantics, custom enum types, and `FOR UPDATE` locking behaviors), Spring Boot integration tests spin up ephemeral PostgreSQL Docker containers:
```java
@Testcontainers
@SpringBootTest
class LedgerTransactionIntegrationTest {
    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }
}
```
* **Zero-Balance Constraint Verification**: Test suites deliberately attempt unbalanced transactions (e.g., $100 debit with only $80 credit) and verify that the application layer aborts and rolls back atomically.

### Scenario C: Production Scale
* **Connection Management**: PostgreSQL forks a new OS process per connection (~2-10 MB RAM overhead per connection). 1,000 direct connections would exhaust system resources. In production, CasinoCore uses **PgBouncer** in transaction pooling mode or **AWS RDS Proxy** in front of PostgreSQL, allowing thousands of application pods to multiplex over 50-100 physical database connections.
* **Table Partitioning**: In a casino processing 200 bets per second, `ledger_entries` accumulates ~17 million rows per day. Range partitioning by month or week is configured:
```sql
CREATE TABLE ledger_entries (
    id UUID NOT NULL,
    transaction_id UUID NOT NULL,
    account_id UUID NOT NULL,
    amount NUMERIC(18, 4) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL
) PARTITION BY RANGE (created_at);

CREATE TABLE ledger_entries_2026_10 PARTITION OF ledger_entries
    FOR VALUES FROM ('2026-10-01') TO ('2026-11-01');
```
* **Snapshotting Balances**: Summing millions of rows (`SELECT SUM(amount) FROM ledger_entries WHERE account_id = ?`) degrades query latency over time. A materialized balance snapshot table is maintained periodically (or updated via event streams), computing the current balance as:
$$\text{Current Balance} = \text{Latest Verified Snapshot} + \sum \text{Ledger Entries Since Snapshot}$$

### Scenario D: Failure & Recovery
* **Power Failure / Hard Crash**:
  If the host server abruptly loses power, unwritten pages in `shared_buffers` in RAM disappear. Upon reboot, PostgreSQL initiates crash recovery:
  1. Inspects the `pg_control` file to identify the last clean checkpoint LSN.
  2. Scans WAL files forward from that LSN.
  3. Re-applies all committed changes to the 8KB disk blocks.
  4. Discards uncommitted transactions. Zero ledger corruption occurs.
* **Replication Lag & Failover**:
  Production runs a Primary read/write node with multiple Streaming Standby Replicas. If the Primary fails, orchestration tools (e.g., Patroni with Raft/etcd) elect a healthy replica, promote it to primary, and re-route connection pool traffic with minimal recovery time objective (RTO).

---

## 5. Interview Cheat Sheet
### Top 3 questions recruiters/senior engineers ask about this topic

#### 1. Why should a financial gaming application use an immutable double-entry ledger instead of updating a mutable balance column?
*Model Answer*: 
"A mutable balance column updated via `UPDATE users SET balance = balance - 100` is susceptible to concurrency race conditions, provides zero audit trail, and cannot explain discrepancies when discrepancies arise. An immutable double-entry ledger guarantees that every transaction consists of matching debits and credits that sum to zero across liability, revenue, and asset accounts. It turns the database into an append-only audit log where money is conserved by mathematical definition. Balances become derived state, enabling retroactive auditing, deterministic time-travel balance queries, and strict compliance with financial regulations."

#### 2. What are the trade-offs between PostgreSQL Isolation Levels (`READ COMMITTED` vs `REPEATABLE READ` vs `SERIALIZABLE`) in high-throughput ledger operations?
*Model Answer*:
"`READ COMMITTED` allows maximum throughput and never encounters serialization failures on reads, but it allows non-repeatable reads and phantom rows; if balance checks and ledger inserts are separated, two concurrent bets could overdraw an account without explicit row-level locking (`SELECT ... FOR UPDATE`). `REPEATABLE READ` guarantees a snapshot view from the start of the transaction and throws a serialization failure if another transaction updates the same row concurrently, requiring application retry loops. `SERIALIZABLE` eliminates all concurrency anomalies (including write skew) using Serializable Snapshot Isolation (SSI) via predicate locks, but introduces heavy CPU lock-tracking overhead and frequent serialization aborts under high write contention. For CasinoCore, we use `READ COMMITTED` paired with explicit pessimistic row locks on parent accounts or optimistic idempotency keys to balance maximum throughput with zero financial discrepancies."

#### 3. How does PostgreSQL's MVCC and Write-Ahead Logging (WAL) affect storage, vacuuming, and write latency?
*Model Answer*:
"Under PostgreSQL MVCC, an update or delete leaves the old row on disk marked with an `xmax` and writes a new row tuple with a new `xmin`. Over time, dead tuples accumulate, causing table and index bloat. The `VACUUM` daemon (and Autovacuum) must regularly scan pages to reclaim dead tuple slots and freeze transaction IDs to prevent 32-bit transaction wraparound crashes. For write latency, every commit requires flushing the WAL buffer to disk via `fsync()`. If disk IOPS cannot keep up with WAL flushes, write latency spikes across the entire system. In high-frequency ledger architectures, we make ledger entries append-only (avoiding updates/deletes and eliminating vacuum bloat on that table) and place WAL logs on high-IOPS NVMe drives."

### Keywords you must mention in an interview
* **Double-Entry Bookkeeping** (Debits = Credits, Balance Conservation)
* **ACID** (Atomicity, Consistency, Isolation, Durability)
* **MVCC** (Multi-Version Concurrency Control, `xmin`, `xmax`, Dead Tuples)
* **WAL** (Write-Ahead Logging, `fsync`, Checkpoints, Crash Recovery)
* **Serializable Snapshot Isolation (SSI)** & **`SELECT ... FOR UPDATE`**
* **Idempotency Key & Append-Only Architecture**
* **PgBouncer / Connection Multiplexing**
* **Autovacuum & Table Bloat Mitigation**

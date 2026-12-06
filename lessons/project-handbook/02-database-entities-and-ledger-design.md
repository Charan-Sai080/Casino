# Chapter 02: Database Entities & Ledger Design

## 1. Where We Are in the Journey

Our Spring Boot skeleton compiles and our PostgreSQL container (`casino_postgres`) is running on port `5432`. Now we need to design how CasinoCore stores **anonymous player accounts** and **virtual money** permanently on disk.

**Commits & Docs covered in this chapter:**
- `5756124` — *feat: Implement Core Entities and Repositories for Milestone 1*
- `b01c9c4` — *fix: Address Reviewer feedback on Core Entities constraints and annotations*
- `91b92bc` — *docs: Expose project tracking and milestones to public folders for portfolio visibility*
- Architecture & Plan context: `.claude/state/architecture-m1.md`, `milestones/milestone-1-plan.md`

---

## 2. The Problem & The Goal

### Plain-English Analogy
Suppose you run a bank. Would you keep customer money by erasing a pencil number on a sticky note (`balance = 1000`, erase it, write `900`)? Never! If someone claims *"Hey, 100 credits disappeared!"*, a single overwritten number gives you zero proof of *when*, *why*, or *which bet* changed it.

Instead, banks use an **immutable ledger** (a checkbook / accounting journal): you **never erase or overwrite past rows**. You only append new entries:
- `+10000.0000 INITIAL_GRANT`
- `-100.0000 BET`
- `+195.0000 WIN`

Your current balance is simply the mathematical sum of all rows for your account!

### The Exact Technical Problems We Had to Solve
1. **Why `double` / `float` destroys money**: In Java, `double` uses IEEE-754 binary floating-point math. Run `System.out.println(0.1 + 0.2);` in Java—it prints `0.30000000000000004`! Across millions of bets and payouts, binary rounding drift creates or destroys money. We must use **`java.math.BigDecimal`** in Java and **`NUMERIC(19, 4)`** in PostgreSQL.
2. **Why `accounts.id` cannot be `1, 2, 3...` (`AUTO_INCREMENT`)**: Sequential integer IDs let an attacker guess `/accounts/1`, `/accounts/2`, `/accounts/3` (ID enumeration). Using **`UUID`** (128-bit random identifiers like `550e8400-e29b-41d4-a716-446655440000`) prevents enumeration and lets distributed nodes generate IDs independently.
3. **Why `accounts` has NO `balance` column**: As documented in `.claude/state/task-board.md` (`b01c9c4`) and `.claude/state/architecture-m1.md`, the authoritative balance is computed from `wallet_transactions` (the ledger) and cached in Redis—there is no mutable `balance` column on `Account` that can drift out of sync with the ledger.

---

## 3. Prerequisites Explained from Scratch

### A. Relational Databases & PostgreSQL
Think of PostgreSQL as a collection of strictly typed **Excel spreadsheets on steroids** stored safely on disk:
- **Table** (`accounts`, `wallet_transactions`): Like a Java class definition, every row is an instance and every column has a strict data type.
- **Primary Key (`PK`)**: A unique identifier column (`id`) that uniquely identifies every row.
- **Foreign Key (`FK`)**: A pointer column (`account_id` in `wallet_transactions`) that PostgreSQL *guarantees* must match an existing `id` in `accounts`. You cannot insert a transaction for a non-existent account!
- **Constraints (`NOT NULL`, `UNIQUE`, `CHECK`)**: Database-enforced rules. Even if a buggy Java program tries to insert a `null` amount or reuse an `idempotency_key`, PostgreSQL rejects the `INSERT` immediately.
- **Indexes**: Like a book's index at the back—lets Postgres jump straight to all transactions for `account_id = X` instead of scanning every row in the table.

### B. ORM, JPA, and Hibernate (No Raw SQL Boilerplate)
In basic Java (JDBC), talking to a database means writing string SQL queries, opening `Connection`s, looping over `ResultSet`, and manually copying every column into a Java object.

- **ORM (Object-Relational Mapping)**: Automatically maps a Java `class` (`Account`) to a SQL table (`accounts`), and each Java field (`BigDecimal amount`) to a SQL column (`amount NUMERIC(19,4)`).
- **JPA (Jakarta Persistence API)**: The standard Java specification—annotations like `@Entity`, `@Table`, `@Id`, `@Column`, `@ManyToOne`.
- **Hibernate**: The engine behind `spring-boot-starter-data-jpa` that reads those annotations and generates real PostgreSQL `CREATE TABLE`, `INSERT`, `SELECT` SQL at runtime.
- **Spring Data JPA (`JpaRepository<Account, UUID>`)**: You write an **interface** with zero implementation code, and Spring Data generates the concrete implementation class at startup, giving you `.save()`, `.findById()`, `.findAll()`, `.delete()` for free!

### C. Lombok (`@Getter`, `@Setter`, `@Builder`)
Java classes often need 50 lines of repetitive getters, setters, and constructors. **Lombok** generates those methods automatically during compilation (`javac`) from annotations like `@Getter` and `@Setter`—keeping source files clean. *(And as we'll see below, `@Data` is dangerous on JPA `@Entity` classes!)*

---

## 4. Technologies & Specific Features Used

| Technology | Specific Feature Used | Why It Solves Our Problem |
|---|---|---|
| **PostgreSQL** | `UUID`, `NUMERIC(19,4)`, `NOT NULL`, `UNIQUE`, Foreign Key (`account_id`) | Exact base-10 decimal math up to 19 total digits (4 after decimal); DB-level enforcement of non-null fields & unique idempotency keys |
| **JPA / Hibernate** | `@Entity`, `@Table`, `@Id`, `@GeneratedValue(strategy = GenerationType.UUID)`, `@ManyToOne`, `@JoinColumn`, `@Column`, `@CreationTimestamp` | Auto-creates/updates `accounts` and `wallet_transactions` tables (`spring.jpa.hibernate.ddl-auto=update`) with exact column constraints |
| **Spring Data JPA** | `JpaRepository<T, UUID>`, `@Repository` | Eliminates DAO/JDBC boilerplate for CRUD operations |
| **Lombok** | `@Getter`, `@Setter`, `@NoArgsConstructor`, `@AllArgsConstructor`, `@Builder`, `@EqualsAndHashCode(onlyExplicitlyIncluded = true)` | Safe entity boilerplate without crashing Hibernate lazy proxies |

---

## 5. Our Plan & Code Walkthrough

### Step 1: Database Connection Settings (`src/main/resources/application.properties`)
Added in commit `5756124`:
```properties
spring.application.name=CasinoCore
spring.datasource.url=jdbc:postgresql://localhost:5432/casinocore
spring.datasource.username=casino
spring.datasource.password=casino
spring.jpa.hibernate.ddl-auto=update
```
- `jdbc:postgresql://localhost:5432/casinocore` matches `docker-compose.yml` (`POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD`, port `5432`).
- `spring.jpa.hibernate.ddl-auto=update` tells Hibernate: *"On startup, inspect `Account` and `WalletTransaction`, and create or alter tables in PostgreSQL to match."* (Great for local dev; in production you eventually switch to migration tools like Flyway/Liquibase.)

### Step 2: `Account.java` (`src/main/java/com/casino/core/domain/Account.java`)
```java
@Entity
@Table(name = "accounts")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@EqualsAndHashCode(onlyExplicitlyIncluded = true)
public class Account {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @EqualsAndHashCode.Include
    private UUID id;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    public UUID getId() {
        return id;
    }

}
```
**Walkthrough:**
- `@Table(name = "accounts")`: Maps to table `accounts` (plural SQL convention; avoids reserved SQL keywords).
- `@Id` + `@GeneratedValue(strategy = GenerationType.UUID)`: Hibernate automatically generates a random `UUID` before inserting a new row.
- `@CreationTimestamp` + `@Column(nullable = false, updatable = false)`: Hibernate fills `createdAt` with the current UTC `Instant` on insert, marks the SQL column `NOT NULL`, and never includes it in `UPDATE` statements.
- `@EqualsAndHashCode(onlyExplicitlyIncluded = true)` + `@EqualsAndHashCode.Include` on `id`: Two `Account` objects represent the same DB row if and only if their `id` matches.
- Explicit `public UUID getId()`: Added in commit `7b32bc1` as a safeguard so calling `account.getId()` always compiles even if an environment skips Lombok annotation processing.

### Step 3: `WalletTransaction.java` (`src/main/java/com/casino/core/domain/WalletTransaction.java`)
```java
@Entity
@Table(name = "wallet_transactions")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@EqualsAndHashCode(onlyExplicitlyIncluded = true)
public class WalletTransaction {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @EqualsAndHashCode.Include
    private UUID id;

    @ManyToOne
    @JoinColumn(name = "account_id", nullable = false)
    private Account account;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(nullable = false)
    private String transactionType;

    @Column(unique = true)
    private String idempotencyKey;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private Instant createdAt;
    // (plus explicit no-arg constructor and setters added in d240a97)
}
```
**Walkthrough:**
- `@ManyToOne` + `@JoinColumn(name = "account_id", nullable = false)`: Many transactions belong to one `Account`. In PostgreSQL, this creates a `UUID account_id NOT NULL` foreign key column referencing `accounts(id)`.
- `@Column(nullable = false, precision = 19, scale = 4)`: Maps to PostgreSQL `NUMERIC(19, 4)`—up to 15 digits before the decimal point and 4 after (e.g., `10000.0000`).
- `@Column(unique = true)` on `idempotencyKey`: Creates a PostgreSQL `UNIQUE` constraint. Even if Redis goes down completely, PostgreSQL physically forbids two rows with the same `idempotency_key`! *(Note: in SQL, multiple `NULL` values are allowed in a `UNIQUE` column, so transactions without an idempotency key don't collide.)*

### Step 4: `AccountRepository.java` & `WalletTransactionRepository.java`
In commit `5756124`, both started as clean interfaces:
```java
@Repository
public interface AccountRepository extends JpaRepository<Account, UUID> {
}
```
```java
@Repository
public interface WalletTransactionRepository extends JpaRepository<WalletTransaction, UUID> {
}
```
*(In Chapter 04 we'll see the custom `@Lock` and `@Query` methods added to these interfaces!)*

---

## 6. Real Hurdles We Hit & How We Solved Them

### Hurdle: Reviewer Rejection of Core Entities (`5756124` $\rightarrow$ `b01c9c4`)
In commit `5756124`, the initial `Account` and `WalletTransaction` classes looked innocent—only ~30 lines each—but the Reviewer **rejected Task 1** (`.claude/state/task-board.md` in `b01c9c4`) for 5 specific production bugs, plus 1 architectural boundary decision:

| # | Flaw in `5756124` | Why It Breaks in Production | Exact Fix in `b01c9c4` |
|---|---|---|---|
| 1 | Used Lombok `@Data` on `@Entity` | `@Data` generates `equals()`, `hashCode()`, and `toString()` using **all fields** (including `@ManyToOne Account account`). With JPA lazy loading or circular relationships, calling `toString()` or putting entities in a `HashSet` triggers extra DB queries, `LazyInitializationException`, or `StackOverflowError`. | Replaced `@Data` with `@Getter`, `@Setter`, and `@EqualsAndHashCode(onlyExplicitlyIncluded = true)` with `@EqualsAndHashCode.Include` on `id` only. |
| 2 | Bare `private BigDecimal amount;` | Without `precision`/`scale`, Hibernate defaults `BigDecimal` to `NUMERIC(38,2)` (only 2 decimal places—breaking fractional multipliers/edge math) and allows `NULL`! | Added `@Column(nullable = false, precision = 19, scale = 4)`. |
| 3 | Bare `private String transactionType;` | Allowed `NULL` transaction types in SQL. | Added `@Column(nullable = false)`. |
| 4 | Bare `private String idempotencyKey;` | No database-level uniqueness guarantee; if app-level caching missed, duplicate rows could be inserted. | Added `@Column(unique = true)`. |
| 5 | Bare `private Instant createdAt;` | Was `null` unless manually set in Java, and could accidentally be overwritten on updates. | Added `@CreationTimestamp` and `@Column(nullable = false, updatable = false)`. |
| 6 | Reviewer suggested adding `Account.balance` | Would violate the ledger architecture by creating two sources of truth (a mutable column vs the ledger sum). | **Architectural override**: Documented in `task-board.md` to reject adding `Account.balance` and keep balance as a ledger projection cached in Redis. |

---

## 7. Manual Without-AI Playbook

Once Docker (`docker compose up -d`) and Spring Boot (`./mvnw spring-boot:run`) have run at least once, Hibernate has created the tables inside `casino_postgres`. Inspect them directly without any GUI or AI!

### 1. Connect to PostgreSQL Inside Docker
```bash
docker exec -it casino_postgres psql -U casino -d casinocore
```
You are now at the `casinocore=#` SQL prompt.

### 2. Inspect Tables, Columns, Foreign Keys, and Unique Constraints
```sql
-- List all tables in the database
\dt

-- Inspect exact columns, types, NOT NULL, and indexes/constraints on accounts
\d accounts

-- Inspect wallet_transactions (verify numeric(19,4), FK to accounts, and UNIQUE on idempotency_key)
\d wallet_transactions
```
Look at the `Indexes:` section at the bottom of `\d wallet_transactions`—you will see the primary key index AND the PostgreSQL unique constraint generated from `@Column(unique = true)`!

### 3. Query Rows Manually
```sql
SELECT id, created_at FROM accounts;

SELECT id, account_id, amount, transaction_type, idempotency_key, created_at
FROM wallet_transactions
ORDER BY created_at DESC;
```
Type `\q` and press Enter to exit `psql`.

### 4. Diagnosing Hibernate Constraint Violations
If your app throws `DataIntegrityViolationException` / `PSQLException`:
1. Read the `Caused by: org.postgresql.util.PSQLException: ERROR:` line in the logs:
   - `null value in column "transaction_type" violates not-null constraint` $\rightarrow$ You forgot to set a required field before `.save()`.
   - `duplicate key value violates unique constraint ...` $\rightarrow$ Same `idempotency_key` inserted twice.
   - `violates foreign key constraint` $\rightarrow$ Trying to save a `WalletTransaction` with an unsaved/non-existent `Account`.

### Self-Check Exercise
1. Connect with `psql` and run `\d wallet_transactions`. Confirm the exact SQL column type of `amount` is `numeric(19,4)` and `idempotency_key` has a `UNIQUE` constraint.
2. Why would adding `balance NUMERIC(19,4)` directly onto the `accounts` table be dangerous if we already have `wallet_transactions`? *(Answer in 1 sentence: Two mutable copies of money can drift out of sync if a bug updates one without the other; a single append-only ledger has one source of truth.)*

---

**Next Chapter:** **[03-anonymous-distributed-sessions.md](./03-anonymous-distributed-sessions.md)** — Giving players instant anonymous identity across multiple servers using Cookies, Spring Session, and Redis.

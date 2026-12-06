# Chapter 04: Wallet Concurrency & Double-Spend Protection

## 1. Where We Are in the Journey

Players can now open CasinoCore and immediately receive an anonymous `Account` tracked across servers via a Redis-backed `SESSION` cookie. Now we reach the financial core: **depositing and betting virtual credits without ever letting two concurrent requests spend the same money twice**.

**Commits covered in this chapter:**
- `d240a97` — *feat: Implement Wallet Ledger with Pessimistic Locking*
- `8a39cc5` — *fix: Address edge cases in Wallet Ledger implementation*
- `191c53a` — *docs: Update progress after Task 3 approval*

---

## 2. The Problem & The Goal

### Plain-English Analogy
Suppose you have **\$100** in your bank account. You walk up to ATM #1 and your friend walks up to ATM #2 **at the exact same millisecond**, and both of you ask to withdraw **\$100**.

Without locking:
1. ATM #1 asks the database: *"What is the balance?"* $\rightarrow$ `100`.
2. ATM #2 asks the database: *"What is the balance?"* $\rightarrow$ `100`.
3. ATM #1 checks `100 >= 100` (true!) and inserts `-100`.
4. ATM #2 checks `100 >= 100` (true!) and inserts `-100`.

Congratulations—you just spent **\$200** from a **\$100** balance! In computer science, this is a **TOCTOU (Time-of-Check to Time-of-Use) race condition**, and in financial systems it is called a **Double-Spend Attack**.

### Why Java's `synchronized` Cannot Save You
If you know intermediate Java, your first instinct might be: *"Just put `synchronized` on `processTransaction()`!"*

That fails for two huge reasons:
1. **Single-JVM illusion**: `synchronized` (or `ReentrantLock`) only locks threads inside **one JVM process**. In a distributed backend with Server Pod 1 and Server Pod 2, Pod 1 has its own JVM lock and Pod 2 has a completely different JVM lock—both execute simultaneously!
2. **All-users bottleneck**: Even on one server, putting `synchronized` on the method forces Alice in Tokyo to wait while Bob in New York places a bet!

We need a lock that:
- Lives inside **PostgreSQL** (shared by all backend pods), and
- Locks **only the specific player's `accounts` row**, so Alice and Bob run in parallel while two requests for Alice line up single-file!

---

## 3. Prerequisites Explained from Scratch

### A. ACID Transactions (`@Transactional`)
A database **Transaction** groups multiple SQL statements into an **all-or-nothing** unit:
- **Atomicity**: Either every SQL operation inside the transaction succeeds (`COMMIT`), or if anything fails, everything is undone (`ROLLBACK`).
- **Consistency**: Database constraints (`NOT NULL`, `UNIQUE`, `FK`) are never left half-broken.
- **Isolation**: Concurrent transactions don't see each other's half-finished writes.
- **Durability**: Once committed, the data survives power loss.

In Spring, putting `@Transactional` on a public service method tells Spring:
1. Open a PostgreSQL transaction (`BEGIN`) before the method starts.
2. If the method returns normally, `COMMIT`.
3. If the method throws an unchecked **`RuntimeException`** (like `InsufficientFundsException` or `IllegalArgumentException`), automatically `ROLLBACK`! *(Warning: by default, checked exceptions do NOT trigger rollback unless you write `@Transactional(rollbackFor = Exception.class)`.)*

### B. Pessimistic Row Locking (`SELECT ... FOR UPDATE`)
Think of **Pessimistic Locking** like a **velvet rope for one VIP seat** inside PostgreSQL:
- When Transaction A executes `SELECT * FROM accounts WHERE id = '...' FOR UPDATE`, PostgreSQL places an **exclusive write lock** on **that single row** in `accounts` until Transaction A finishes (`COMMIT` or `ROLLBACK`).
- When Transaction B arrives 1 millisecond later and runs the exact same `SELECT ... FOR UPDATE` for the same `account_id`, PostgreSQL **pauses Transaction B right at that line**!
- Only after Transaction A inserts its `-100` row and commits does PostgreSQL release the row lock and wake Transaction B up—which then reads the updated balance (`0`), sees insufficient funds, and throws `InsufficientFundsException`!
- Meanwhile, Transaction C for a *different* `account_id` does not pause at all.

### C. DTOs (Data Transfer Objects) & Jakarta Validation
Why don't we pass our database `@Entity` (`WalletTransaction`) directly as the HTTP JSON request body?
Because an entity has internal fields (`id`, `account`, `createdAt`) that the client must never supply or forge! Instead, we create a small input class called a **DTO** (`TransactionRequest`) containing only the fields the client is allowed to send (`amount`, `type`, `idempotencyKey`).

### D. Custom Exceptions & Global Error Handling (`@ResponseStatus` / `@ControllerAdvice`)
Normally, if a Java controller throws an unhandled `RuntimeException`, Spring returns **HTTP 500 Internal Server Error** (and logs a scary server failure), even when it was simply the user's fault (e.g., insufficient funds or invalid input).
- `@ResponseStatus(HttpStatus.BAD_REQUEST)` on a custom exception class tells Spring: *"Whenever this exception escapes a controller, return HTTP 400 Bad Request instead of 500."*
- `@ControllerAdvice` + `@ExceptionHandler` (`GlobalExceptionHandler`) acts like a global `catch` block wrapping *all* controllers in one central place.

---

## 4. Technologies & Specific Features Used

| Technology | Specific Feature Used | Why It Solves Our Problem |
|---|---|---|
| **Spring Transactions** | `@Transactional` | Keeps row lock, balance calculation, and ledger insert in one atomic DB transaction |
| **PostgreSQL + Spring Data JPA** | `@Lock(LockModeType.PESSIMISTIC_WRITE)` + `@Query` | Emits `SELECT ... FOR UPDATE` to serialize concurrent transactions on the same account across all app instances |
| **Spring Data JPA** | `@Query("SELECT COALESCE(SUM(t.amount), 0.0) ...")` | Computes authoritative ledger sum directly in Postgres; `COALESCE(..., 0.0)` handles accounts with zero rows |
| **Spring Web MVC** | `@SessionAttribute(name = "account_id", required = false)` | Safely extracts the `account_id` string from the Redis session without trusting client-supplied IDs |
| **Spring Exception Handling** | `InsufficientFundsException` (`@ResponseStatus(HttpStatus.BAD_REQUEST)`), `GlobalExceptionHandler` | Converts business/validation errors cleanly into HTTP 400 instead of HTTP 500 |

---

## 5. Our Plan & Code Walkthrough

### Step 1: Locking Query in `AccountRepository.java`
```java
@Repository
public interface AccountRepository extends JpaRepository<Account, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM Account a WHERE a.id = :id")
    Optional<Account> findByIdForUpdate(@Param("id") UUID id);
}
```
Notice why we lock the `Account` row (`accounts` table) rather than locking `wallet_transactions`:
- A brand-new account has **0 rows** in `wallet_transactions`—you cannot lock rows that don't exist yet!
- Every account always has **exactly 1 row** in `accounts`, making it the perfect lock anchor for all transactions belonging to that player.

### Step 2: Balance Query in `WalletTransactionRepository.java`
```java
@Repository
public interface WalletTransactionRepository extends JpaRepository<WalletTransaction, UUID> {
    @Query("SELECT COALESCE(SUM(t.amount), 0.0) FROM WalletTransaction t WHERE t.account.id = :accountId")
    BigDecimal getBalanceForAccount(@Param("accountId") UUID accountId);
}
```
- `SUM(t.amount)` adds all deposits/wins (`+`) and bets/withdrawals (`-`).
- `COALESCE(..., 0.0)` prevents `SUM` from returning `null` when the account has zero transactions yet.

### Step 3: `WalletService.java` (as of `8a39cc5`)
```java
@Transactional
public BigDecimal processTransaction(UUID accountId, BigDecimal amount, String type, String idempotencyKey) {
    if (amount == null) throw new IllegalArgumentException("Amount cannot be null");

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
```
*(Notice: in `8a39cc5`, `WalletService` didn't yet negate `BET`/`WITHDRAWAL` when positive validation was later added—we'll see that exact bug and fix in Chapter 05!)*

### Step 4: `TransactionRequest.java` & `InsufficientFundsException.java`
- `TransactionRequest.java` holds `BigDecimal amount`, `String type`, `String idempotencyKey`.
- `InsufficientFundsException.java` extends `RuntimeException` and is annotated with `@ResponseStatus(HttpStatus.BAD_REQUEST)`.

### Step 5: `WalletController.java` (as of `8a39cc5`)
```java
@PostMapping("/transactions")
public ResponseEntity<BigDecimal> processTransaction(
        @RequestBody TransactionRequest request, 
        @SessionAttribute(name = "account_id", required = false) String accountIdStr) {
    
    if (accountIdStr == null) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
    }
    
    UUID accountId = UUID.fromString(accountIdStr);

    BigDecimal newBalance = walletService.processTransaction(
            accountId,
            request.getAmount(),
            request.getType(),
            request.getIdempotencyKey()
    );

    return ResponseEntity.ok(newBalance);
}
```

---

## 6. Real Hurdles We Hit & How We Solved Them

In commit `d240a97`, the initial Wallet Ledger was implemented—and the Reviewer rejected Task 3 with **5 distinct runtime bugs** (all fixed in `8a39cc5` and recorded in `.claude/state/task-board.md`):

| # | Bug in `d240a97` | What Actually Crashes at Runtime | Exact Fix in `8a39cc5` |
|---|---|---|---|
| 1 | `WalletController` injected `HttpSession session` directly without null safety | Calling `session.getAttribute(...)` when no cookie exists still triggers Spring/Servlet session lookup cleanly only if handled carefully; worse, mixing session plumbing into controller logic clutters tests. | Switched to `@SessionAttribute(name = "account_id", required = false) String accountIdStr` and returned `401 Unauthorized` when `null`. |
| 2 | `UUID accountId = (UUID) session.getAttribute("account_id");` | **Guaranteed `ClassCastException`!** Remember Chapter 03: `SessionController` stored `account.getId().toString()` (a `String`), NOT a `UUID` object! Casting `String` to `UUID` crashes every request with HTTP 500! | Changed to `String accountIdStr` + `UUID.fromString(accountIdStr)`. |
| 3 | No `null` check on `amount` in `WalletService` | If client JSON omitted `amount`, `amount.compareTo(BigDecimal.ZERO)` threw a `NullPointerException` (HTTP 500). | Added `if (amount == null) throw new IllegalArgumentException("Amount cannot be null");` (and later `@NotNull` + `@Valid` in `3cecf6d`). |
| 4 | `SELECT COALESCE(SUM(t.amount), 0)` in `WalletTransactionRepository` | **Subtle JPQL `ClassCastException`!** Because `0` is an integer literal, Hibernate/Postgres can return an `Integer`/`BigDecimal` type mismatch when the table is empty (`0` rows), breaking the `BigDecimal` return type! | Changed `0` $\rightarrow$ `0.0` (`SELECT COALESCE(SUM(t.amount), 0.0) ...`). |
| 5 | `InsufficientFundsException` had no HTTP status mapping | Throwing it returned **HTTP 500 Internal Server Error** instead of **HTTP 400 Bad Request**. | Added `@ResponseStatus(HttpStatus.BAD_REQUEST)` to `InsufficientFundsException`. |

---

## 7. Manual Without-AI Playbook

### 1. Watch `SELECT ... FOR UPDATE` SQL Logs Live
Temporarily add this line to `application.properties` (or pass it as a CLI flag without editing any file!):
```bash
./mvnw spring-boot:run -Dspring-boot.run.arguments="--spring.jpa.show-sql=true"
```
When you call `POST /api/wallet/transactions`, watch the console output—you will see Hibernate emit:
1. `select a1_0.id, a1_0.created_at from accounts a1_0 where a1_0.id=? for no key update` (or `for update`—PostgreSQL row lock!)
2. `select coalesce(sum(wt1_0.amount), 0.0) from wallet_transactions wt1_0 where wt1_0.account_id=?`
3. `insert into wallet_transactions (...) values (...)`

### 2. Manually Prove PostgreSQL Row Locking Using Two `psql` Terminals
Open **two** terminal windows, both connected to Postgres (`docker exec -it casino_postgres psql -U casino -d casinocore`):

**Terminal 1:**
```sql
BEGIN;
SELECT * FROM accounts LIMIT 1 FOR UPDATE;
-- Leave this transaction open (do NOT type COMMIT yet)!
```

**Terminal 2:**
```sql
BEGIN;
SELECT * FROM accounts LIMIT 1 FOR UPDATE;
-- Observe: Terminal 2 FREEZES and waits!
```

Now go back to **Terminal 1** and type `COMMIT;`. The instant you press Enter, **Terminal 2** unblocks and returns the row! That is the exact velvet-rope mechanism protecting CasinoCore against double-spend attacks across any number of servers.

*(Don't forget to type `COMMIT;` in Terminal 2 as well so you don't leave an open transaction!)*

### 3. Understanding Spring `@Transactional` Rollback Rules
Check yourself on these two Java rules:
- Throws `InsufficientFundsException` (extends `RuntimeException`) $\rightarrow$ **Auto-ROLLBACK** (row lock released, no row inserted).
- Throws `IOException` (checked `Exception`) $\rightarrow$ **Auto-COMMIT** unless `@Transactional(rollbackFor = Exception.class)` is set! Always extend `RuntimeException` for business exceptions in Spring.

### Self-Check Exercise
1. Create a session (`curl -i -c /tmp/cookies.txt -X POST http://localhost:8080/api/sessions`), then test depositing `100` and withdrawing/betting too much (`500`) via `curl`—verify the HTTP status codes (`200` vs `400` / `401`). *(Wait until Chapter 05 to see how `type: "BET"` negation works in the final code!)*
2. In `WalletService.java`, what would happen if we removed `@Transactional` while keeping `@Lock(LockModeType.PESSIMISTIC_WRITE)`? *(Answer: Hibernate throws `TransactionRequiredException` or releases the row lock immediately after the `SELECT`, destroying double-spend protection!)*

---

**Next Chapter:** **[05-caching-idempotency-and-hardening.md](./05-caching-idempotency-and-hardening.md)** — Redis caching, atomic `SET NX EX` idempotency, Degraded Mode, Spring AOP proxy bypass, and Milestone 1 hardening.

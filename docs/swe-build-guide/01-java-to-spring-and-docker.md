# Chapter 1: From Intermediate Java to Spring Boot, Docker & ACID Ledger

If you know intermediate Java (classes, interfaces, generics, collections, `try/catch`, basic JDBC), you already know 70% of what you need for backend engineering. Spring Boot simply removes boilerplate (`main()` HTTP server setup, manual JDBC connection pools, manual JSON parsing) so you can focus on business invariants.

---

## 1. The Spring Boot Mental Model (Java -> Spring)

In plain Java, you wire objects yourself:
```java
AccountRepository repo = new JdbcAccountRepository(dataSource);
WalletService service = new WalletService(repo);
```
In **Spring Boot** (`pom.xml` uses `spring-boot-starter-parent` `3.3.4` and Java `17`):
- **`@SpringBootApplication`** (`CasinoCoreApplication.java`): Scans `com.casino.core.*` and creates a container (ApplicationContext) of singleton objects called **Beans**.
- **`@Entity` & `JpaRepository`** (`Account.java`, `AccountRepository.java`): Hibernate/JPA maps Java classes to PostgreSQL tables. Instead of writing `SELECT * FROM accounts WHERE id = ?`, extending `JpaRepository<Account, UUID>` gives you `findById`, `save`, etc. automatically.
- **`@Service`** (`WalletService.java`, `SessionService.java`): Holds business logic and transaction boundaries (`@Transactional`).
- **`@RestController`** (`WalletController.java`, `SessionController.java`): Receives HTTP requests, deserializes JSON bodies into Java DTOs (`TransactionRequest.java`), calls a `@Service`, and serializes the return value back to JSON.

> **SWE Rule:** Controllers must be *thin* (validate input, read session, call service, return DTO). Never put SQL queries or balance math inside a `@RestController`.

---

## 2. Running Infrastructure with Docker Compose

Instead of installing PostgreSQL, Redis, and RabbitMQ directly on macOS/Windows, SWEs use **Docker Compose** (`docker-compose.yml`) so every developer runs identical versions:
- **PostgreSQL 16** (port `5432`): Source of truth for accounts, wallet ledger, game rounds, seeds, outbox, and stats.
- **Redis 7** (port `6379`): In-memory store for HTTP sessions (`spring-session-data-redis`), rate limiting, and real-time leaderboards.
- **RabbitMQ 3** (ports `5672` AMQP, `15672` Management UI): Message broker for async stats, leaderboard, and audit workers.

Practice starting and inspecting containers yourself:
```bash
docker compose up -d
docker compose ps
./mvnw spring-boot:run
```

---

## 3. Identity Without Passwords: Anonymous `HttpSession` + Redis

CasinoCore lets players start immediately without an email/password signup wall:
1. Client calls `POST /api/sessions` (`SessionController.java`).
2. `SessionService` creates a new `Account` row in PostgreSQL (starting balance `0.0000`) and stores `accountId` in the server-side `HttpSession`.
3. Spring Session (`spring-session-data-redis`) saves that session in **Redis** and sends an `HttpOnly` `SESSION` cookie back to the browser.
4. On every subsequent request (`GET /api/wallet/balance`, `POST /api/games/dice/bet`), `SessionAccountHelper.java` reads `accountId` from the `HttpSession`—never trusting an `accountId` sent in the JSON body (preventing IDOR / spoofing).

---

## 4. The Financial Core: Append-Only Ledger & Concurrency

### Mistake #1: Using `double` or `float` for Money
In binary floating point, `0.1 + 0.2 == 0.30000000000000004`.
**Fix:** Always use `BigDecimal` in Java (`NUMERIC(19, 4)` in PostgreSQL) with explicit `RoundingMode.HALF_UP` or `RoundingMode.DOWN`.

### Mistake #2: Updating Balance Without a Ledger or Row Lock
Suppose a player has `100.00` and sends **two simultaneous `100.00` bet requests** (two threads):
- Thread A reads `balance = 100.00` -> checks `100 >= 100` (true!)
- Thread B reads `balance = 100.00` -> checks `100 >= 100` (true!)
- Both threads subtract `100.00` -> player just bet `200.00` with `100.00`!

**How CasinoCore Prevents This (`WalletService.java`):**
1. **`@Transactional`**: Wraps the debit/credit in a single database transaction (all-or-nothing).
2. **Pessimistic Row Locking**: `AccountRepository.findByIdForUpdate(accountId)` runs `SELECT ... FOR UPDATE` (`@Lock(LockModeType.PESSIMISTIC_WRITE)`). Thread B blocks at the database row until Thread A commits!
3. **Append-Only Ledger (`WalletTransaction.java`)**: Every balance change inserts an immutable row (`DEPOSIT`, `WITHDRAWAL`, `BET`, `PAYOUT`) recording `amount`, `balanceAfter`, and `referenceId`. Never delete or update ledger rows.
4. **Idempotency (`Idempotency-Key` header)**: Every mutating wallet/bet request carries a UUID `Idempotency-Key`. If a mobile network drops and the client retries the exact same request, the server detects the key (via unique constraint / cached response) and returns the original result instead of charging twice.

---

## 5. Chapter 1 Solo Practice & Verification

Before moving to Chapter 2, verify your implementation from scratch:
1. Start Docker (`docker compose up -d`) and run `./mvnw test`.
2. Hit your running app with `curl` (saving cookies in `/tmp/cookies.txt`):
   ```bash
   curl -i -c /tmp/cookies.txt -X POST http://localhost:8080/api/sessions
   curl -s -b /tmp/cookies.txt http://localhost:8080/api/wallet/balance
   curl -s -b /tmp/cookies.txt -X POST http://localhost:8080/api/wallet/transactions \
     -H "Content-Type: application/json" \
     -H "Idempotency-Key: $(uuidgen)" \
     -d '{"type":"DEPOSIT","amount":1000.00}'
   ```
3. Write a JUnit concurrency test (`ExecutorService` with 10 threads trying to withdraw `200` from a `500` balance) and verify the final balance is `100` (`2` succeed, `8` fail with `InsufficientFundsException`), never negative.

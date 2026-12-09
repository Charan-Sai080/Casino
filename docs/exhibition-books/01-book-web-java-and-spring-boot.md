# Book 1: Zero to Hero — The Web, Java 17, and Spring Boot 3.3.4

> **Audience:** Anyone starting from *"I know nothing about web backends"* all the way to a senior engineer who can design, debug, and harden a production Spring Boot 3.3.4 service.  
> **Ground Truth:** Every file path, class name, annotation, configuration key, and bug in this book is taken directly from the **CasinoCore** codebase.

---

## Table of Contents

1. [Part I: Zero-to-Hero Web & Java Foundations](#part-i-zero-to-hero-web--java-foundations)
2. [Part II: Spring Boot 3.3.4 Architecture & Request Lifecycle](#part-ii-spring-boot-334-architecture--request-lifecycle)
3. [Part III: Algorithms & Core Engineering Concepts Learned](#part-iii-algorithms--core-engineering-concepts-learned)
4. [Part IV: Real Challenges, Mistakes & Fixes in CasinoCore](#part-iv-real-challenges-mistakes--fixes-in-casinocore)
5. [Part V: Build-It-Alone Blueprint](#part-v-build-it-alone-blueprint)

---

## Part I: Zero-to-Hero Web & Java Foundations

### 1.1 What Happens When a Browser Talks to a Backend?

When a player clicks **"Place Bet"** in a browser, there is no magic wire directly into a database. Instead, two separate programs—a **client** (the browser) and a **server** (our Java application)—communicate over a network using **TCP/IP** and **HTTP**.

1. **IP Addresses & TCP Ports:**  
   An IP address identifies a machine on a network (like a building's street address). A **port** (a number from `1` to `65535`) identifies a specific program listening inside that machine (like an apartment number). In CasinoCore, four different services listen on four distinct ports (see `src/main/resources/application.properties` and `src/main/resources/application-prod.properties`):
   - **Port `8080`**: Our Spring Boot HTTP server (`server.port=${PORT:8080}`).
   - **Port `5432`**: PostgreSQL database (`jdbc:postgresql://localhost:5432/casinocore`).
   - **Port `6379`**: Redis in-memory cache & session store (`spring.data.redis.port=6379`).
   - **Port `5672`**: RabbitMQ message broker (`spring.rabbitmq.port=${SPRING_RABBITMQ_PORT:5672}`).

2. **HTTP (Hypertext Transfer Protocol):**  
   HTTP is a plain-text request/response protocol over TCP. Every HTTP request has:
   - **Method + Path**: e.g., `POST /api/wallet/transactions` or `GET /api/wallet/balance`.
   - **Headers**: Key-value metadata, such as `Content-Type: application/json`, `Cookie: SESSION=...`, `Idempotency-Key: <uuid>`, or `X-Correlation-ID: <id>`.
   - **Body** (optional, used in `POST`): Payload bytes, usually JSON.

   Every HTTP response returns:
   - **Status Code**:
     - `200 OK`: Request succeeded.
     - `400 Bad Request`: Client sent invalid input (e.g., negative bet, malformed JSON, insufficient funds).
     - `401 Unauthorized`: Client has no valid session cookie (`account_id` missing or invalid).
     - `409 Conflict`: Concurrent duplicate request with the same `Idempotency-Key` is still in flight, or invalid state transition.
     - `429 Too Many Requests`: Client exceeded the rate limit.
   - **Headers** & **Body**: Response metadata and JSON/text payload.

### 1.2 JSON and Java Objects

Browsers speak **JSON** (JavaScript Object Notation), a text format:
```json
{
  "amount": 50.00,
  "type": "BET",
  "idempotencyKey": "9b1deb4d-3b7d-4bad-9bdd-2b0d7b3dcb6d"
}
```
Java speaks **strongly typed objects**. Spring Boot embeds the **Jackson** library (via `spring-boot-starter-web`) to automatically deserialize incoming JSON into Java DTOs (Data Transfer Objects) like `src/main/java/com/casino/core/dto/TransactionRequest.java`:

```java
package com.casino.core.dto;

import java.math.BigDecimal;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public class TransactionRequest {
    @NotNull
    @Positive
    private BigDecimal amount;
    private String type;
    private String idempotencyKey;
    // getters and setters
}
```
Notice `@NotNull` and `@Positive` from `spring-boot-starter-validation`: before your controller method even runs, Spring validates the deserialized `TransactionRequest` when the parameter is annotated with `@jakarta.validation.Valid`.

### 1.3 Cookies and Distributed Sessions (`HttpSession` + Redis)

HTTP is **stateless**: the server forgets who you are the instant a response finishes. To remember a player across requests without asking for credentials on every click, web apps use **Sessions + Cookies**:

1. The browser sends `POST /api/sessions`.
2. `SessionController` creates a new `Account` in PostgreSQL and calls `session = request.getSession(true); session.setAttribute("account_id", account.getId().toString());`.
3. Because `application.properties` sets `spring.session.store-type=redis`, **Spring Session** stores that session map in **Redis** instead of the JVM's local RAM—meaning any horizontal replica of CasinoCore can read the same session.
4. The server sends back a `Set-Cookie` header containing an opaque session ID. The browser automatically attaches that `Cookie` header on every subsequent request (`GET /api/wallet/balance`, `POST /api/wallet/transactions`).
5. In `application-prod.properties`, we harden that cookie:
   ```properties
   server.servlet.session.cookie.http-only=true
   server.servlet.session.cookie.same-site=${SESSION_COOKIE_SAME_SITE:lax}
   server.servlet.session.cookie.secure=${SESSION_COOKIE_SECURE:true}
   ```
   - `http-only=true`: JavaScript (`document.cookie`) cannot read the cookie (blocks XSS session theft).
   - `same-site=lax`: Prevents cross-site request forgery (CSRF) on state-changing cross-origin requests.
   - `secure=true`: Cookie is only transmitted over encrypted HTTPS.

### 1.4 Java 17, Maven (`pom.xml`), and Spring Boot Starters

Maven (`pom.xml`) is our build tool and dependency manager. CasinoCore inherits from `spring-boot-starter-parent` version **`3.3.4`** and targets **`java.version` = `17`** with **`lombok.version` = `1.18.36`**.

Instead of manually hunting down compatible versions of Tomcat, Jackson, Hibernate, and SLF4J, Spring Boot provides **Starters**:
- `spring-boot-starter-web`: Embedded Tomcat + Spring MVC + Jackson.
- `spring-boot-starter-data-jpa`: Hibernate ORM + Spring Data JPA + HikariCP connection pool.
- `spring-boot-starter-data-redis` & `spring-session-data-redis`: Lettuce Redis client + distributed `HttpSession`.
- `spring-boot-starter-validation`: Bean Validation (`@NotNull`, `@Positive`, `@Valid`).
- `spring-boot-starter-amqp` & `spring-boot-starter-websocket`: RabbitMQ outbox messaging and real-time WebSockets.
- `flyway-core` & `flyway-database-postgresql` + `postgresql` (runtime): Versioned SQL migrations and JDBC driver.
- `spring-boot-maven-plugin`: Packages the entire app and embedded Tomcat into a single executable fat JAR.

---

## Part II: Spring Boot 3.3.4 Architecture & Request Lifecycle

### 2.1 Inversion of Control (IoC) and Dependency Injection (DI)

In plain Java, if Class A needs Class B, you write `B b = new B();`. That hardcodes implementations, makes testing painful, and creates duplicate objects everywhere.

Spring flips this upside down (**Inversion of Control**):
1. `CasinoCoreApplication` (`src/main/java/com/casino/core/CasinoCoreApplication.java`) is annotated with `@SpringBootApplication` and `@EnableCaching`.
2. When `SpringApplication.run(CasinoCoreApplication.class, args)` executes, Spring scans `com.casino.core.*` for stereotypes (`@Component`, `@RestController`, `@Service`, `@Repository`, `@ControllerAdvice`).
3. Spring instantiates each class once (singleton scope by default) inside the **ApplicationContext** (IoC Container) and wires dependencies via **Constructor Injection** (**Dependency Injection**).

For example, look at `WalletController.java`:
```java
@RestController
@RequestMapping("/api/wallet")
public class WalletController {

    private final WalletService walletService;
    private final StringRedisTemplate redisTemplate;

    public WalletController(WalletService walletService, StringRedisTemplate redisTemplate) {
        this.walletService = walletService;
        this.redisTemplate = redisTemplate;
    }
```
Why constructor injection instead of `@Autowired` on fields?
- Dependencies are `final` (immutable after construction).
- You cannot accidentally instantiate `WalletController` in a unit test with `null` dependencies.
- Circular dependencies fail fast at startup.

### 2.2 The Servlet Filter Chain (`OncePerRequestFilter`)

Before a request ever reaches a `@RestController`, it passes through the **Servlet Filter Chain** inside embedded Tomcat. Filters are ideal for cross-cutting concerns (tracing, rate limiting) that apply across all endpoints.

Both custom filters in `com.casino.core.observability` extend `OncePerRequestFilter` (guaranteeing execution exactly once per request, even on internal forwards) and implement `Ordered` to control exact execution order:

```
Incoming HTTP Request
  │
  ▼
[1] CorrelationIdFilter (Order: HIGHEST_PRECEDENCE + 10)
  │   - Reads X-Correlation-ID / X-Request-ID, sanitizes it
  │   - Puts correlationId & accountId into SLF4J MDC
  │   - Sets X-Correlation-ID response header
  ▼
[2] RateLimitFilter (Order: HIGHEST_PRECEDENCE + 30)
  │   - Skips non-/api/ and /api/metrics
  │   - Classifies tier: GAMEPLAY_WRITE | ADMIN | STANDARD
  │   - Checks RedisRateLimiterService -> 429 if exhausted
  ▼
[3] DispatcherServlet ──► @RestController (SessionController / WalletController)
  │                             │
  │                             ▼
  │                       @Service (SessionService / WalletService)
  │                             │
  │                             ▼
  │                       @Repository (AccountRepository / WalletTransactionRepository)
  ▼
[Finally in CorrelationIdFilter]
  - MDC.remove("correlationId"); MDC.remove("accountId");
```

#### `CorrelationIdFilter` (`src/main/java/com/casino/core/observability/CorrelationIdFilter.java`)
- Extracts `X-Correlation-ID` (falling back to `X-Request-ID`).
- **Security sanitization**: Rejects `\r`, `\n` (prevents HTTP header injection / log forging) and enforces `^[A-Za-z0-9._:-]{1,64}$`. Invalid or missing headers get a fresh `UUID.randomUUID().toString()`.
- Resolves `accountId` from `HttpSession` via `SessionAccountHelper.parseAccountId(...)`, defaulting to `"anon"`.
- **Crucial detail**: Calls `MDC.remove(...)` inside a `finally` block. Tomcat reuses worker threads from a pool; without `finally`, the next request on that thread would inherit the previous player's `correlationId` and `accountId` in logs!

#### `RateLimitFilter` (`src/main/java/com/casino/core/observability/RateLimitFilter.java`)
- Enabled by default via `@ConditionalOnProperty(name = "casino.rate-limit.enabled", havingValue = "true", matchIfMissing = true)`.
- `shouldNotFilter(...)` bypasses non-`/api/` paths and `/api/metrics`.
- `classifyTier(...)` assigns `RateLimitTier.GAMEPLAY_WRITE` to `POST` requests on `/api/wallet/**` or `/api/games/**`, `ADMIN` to `/api/admin/**`, and `STANDARD` to everything else.
- `resolveIdentity(...)` prefers `"acct:" + accountId` from the authenticated session, falling back to `"ip:" + sanitizedIp` from the first token of `X-Forwarded-For` or `request.getRemoteAddr()`.
- Emits `X-RateLimit-Limit` and `X-RateLimit-Remaining` on every response. When `!decision.allowed()`, it records a metric, sets `Retry-After` and status `429`, writes `{"error":"Rate limit exceeded. Please retry later."}`, and **returns without calling `filterChain.doFilter(...)`**.

### 2.3 The Four Application Layers in CasinoCore

1. **Controller Layer (`@RestController`)** — HTTP translation only:
   - `SessionController` (`POST /api/sessions`): Checks if a session with `account_id` already exists; if not, calls `sessionService.createSessionAccount()`, rotates the session ID (`request.changeSessionId()`) to prevent session fixation, and stores `account_id` in the session.
   - `WalletController` (`GET /api/wallet/balance`, `POST /api/wallet/transactions`): Extracts `account_id` via `@SessionAttribute`, validates it with `SessionAccountHelper.parseAccountId`, performs fast Redis idempotency checks, delegates to `WalletService`, and caches the resulting balance for 24 hours.
2. **Service Layer (`@Service`)** — Business rules, transaction boundaries, and caching:
   - `SessionService.createSessionAccount()` is `@Transactional`: saves a new `Account` and immediately records an `INITIAL_GRANT` `WalletTransaction` of `10000.00`.
   - `WalletService.getBalance(UUID)` is annotated with `@Cacheable(value = "balances", key = "#accountId")`.
   - `WalletService.processTransaction(...)` is annotated with `@Transactional` and `@CacheEvict(value = "balances", key = "#accountId")` so any balance mutation atomically commits to PostgreSQL and invalidates the Redis cache entry.
3. **Repository Layer (`@Repository`)** — Database access:
   - `AccountRepository extends JpaRepository<Account, UUID>` provides `findByIdForUpdate` with `@Lock(LockModeType.PESSIMISTIC_WRITE)`.
   - `WalletTransactionRepository extends JpaRepository<WalletTransaction, UUID>` computes `getBalanceForAccount` via JPQL `COALESCE(SUM(t.amount), 0.0)`.
4. **Global Exception Handling (`@ControllerAdvice`)** — `GlobalExceptionHandler.java`:
   - Translates Java exceptions thrown by controllers/services into clean HTTP responses:
     - `IllegalArgumentException`, `InsufficientFundsException`, `DataIntegrityViolationException`, `MethodArgumentNotValidException`, `MissingRequestHeaderException`, `MissingServletRequestParameterException`, `HttpMessageNotReadableException`, `MethodArgumentTypeMismatchException` → `400 Bad Request`.
     - `IllegalStateException` → `409 Conflict`.

---

## Part III: Algorithms & Core Engineering Concepts Learned

1. **Servlet Filter Chain & Ordered Middleware (`OncePerRequestFilter`, `Ordered`)**
   - *How it works:* Requests flow through a Russian-doll chain of filters ordered by integer precedence (`HIGHEST_PRECEDENCE + 10` before `+ 30`). Each filter wraps `filterChain.doFilter(request, response)`, allowing pre-processing (MDC setup, rate-limit check) and post-processing (`MDC.remove` in `finally`).
2. **Inversion of Control (IoC) & Constructor-Based Dependency Injection**
   - *How it works:* Spring's `ApplicationContext` builds the dependency graph as a DAG (Directed Acyclic Graph) at boot, injecting `final` dependencies via constructors.
3. **Fixed-Window Distributed Rate Limiting with Fail-Open Degradation (`RedisRateLimiterService`)**
   - *How it works:* Computes `bucket = nowSec / windowSeconds`, atomically increments `ratelimit:<tier>:<identity>:<bucket>` in Redis, sets TTL on `count == 1`, and compares `count <= maxRequestsPerWindow`. If Redis throws a `RuntimeException`, `failOpen(tier)` allows the request so a cache outage never takes down gameplay.
4. **Cache-Aside with Write-Eviction (`@Cacheable` / `@CacheEvict`)**
   - *How it works:* `getBalance` reads from the `"balances"` cache; `processTransaction` evicts the key on completion so stale balances are never served after a bet or deposit.
5. **Session Fixation Protection (`request.changeSessionId()`)**
   - *How it works:* If an attacker tricks a user into using a pre-known session ID before authentication/account creation, `SessionController` calls `request.changeSessionId()` so the authenticated session gets a fresh cryptographic ID.
6. **Edge Idempotency Deduplication (`WalletController`)**
   - *How it works:* Checks `idempotency:wallet:<accountId>:<key>` in Redis for a cached `BigDecimal` replay (`200 OK`), then acquires `lock:wallet:<accountId>:<key>` via `setIfAbsent(..., "PENDING", Duration.ofMinutes(1))` (`409 Conflict` if already locked), and stores the result for 24 hours.

---

## Part IV: Real Challenges, Mistakes & Fixes in CasinoCore

### Challenge 1: `@NoArgsConstructor` Duplicate Constructor Breaking JDK 17 CI
- **The Mistake:** Both `WalletTransaction` (`com.casino.core.domain`) and `GameSeed` (`com.casino.core.fairness`) had Lombok's `@NoArgsConstructor` annotation *and* an explicit `public WalletTransaction() {}` / `public GameSeed() {}` constructor in the class body.
- **The Symptom:** Compilation failed in JDK 17 CI with a duplicate constructor error (`constructor WalletTransaction() is already defined in class WalletTransaction`).
- **The Fix:** Removed `@NoArgsConstructor` from the class annotations on both entities while keeping the explicit no-arg constructors required by JPA/Hibernate.

### Challenge 2: `400` / `409` vs `429` Error Shapes
- **The Subtlety:** In `GlobalExceptionHandler` (`@ControllerAdvice`), validation and domain errors (`IllegalArgumentException`, `InsufficientFundsException`, `MethodArgumentNotValidException`) return `ResponseEntity.badRequest().body(String)` (`400`, plain text), and `IllegalStateException` returns `409 Conflict` (plain text). `WalletController` returns empty-body `401` or `409`. However, `RateLimitFilter` returns `429 Too Many Requests` with `Content-Type: application/json` and `{"error":"Rate limit exceeded. Please retry later."}` written directly to `response.getWriter()`.
- **Why:** Servlet Filters run *before* Spring MVC's `DispatcherServlet`. Exceptions or short-circuits inside a `OncePerRequestFilter` never reach `@ControllerAdvice`, so the filter must serialize its own status code, headers (`Retry-After`), and JSON body.

### Challenge 3: Local HTTP vs Production HTTPS Cookies
- **The Mistake Risk:** Setting `server.servlet.session.cookie.secure=true` globally breaks local `http://localhost:8080` development because browsers refuse to send `Secure` cookies over plain HTTP. Conversely, leaving `secure=false` or `forward-headers-strategy` unset behind a production TLS-terminating reverse proxy breaks session persistence.
- **The Fix:** Split configuration into `application.properties` (local defaults) and `application-prod.properties` (`SPRING_PROFILES_ACTIVE=prod`), enabling `server.forward-headers-strategy=framework`, `http-only=true`, `same-site=${SESSION_COOKIE_SAME_SITE:lax}`, and `secure=${SESSION_COOKIE_SECURE:true}`.

### Challenge 4: `10000.00` Initial Grant vs Mutable Balance Column
- **The Design Lesson:** Rather than adding a `balance` column to `Account` and setting it to `10000.00`, `SessionService.createSessionAccount()` saves an `Account` and inserts a `WalletTransaction` with `INITIAL_GRANT` (`10000.00`) and `idempotencyKey = "initial-grant-" + savedAccount.getId()`. Every balance is derived from the ledger—never stored as a mutable field.

---

## Part V: Build-It-Alone Blueprint

Follow these steps to rebuild CasinoCore's web & Spring Boot layer from scratch without AI assistance:

1. **Initialize Maven (`pom.xml`):**
   - Set `<parent>` to `org.springframework.boot:spring-boot-starter-parent:3.3.4` and `<java.version>17</java.version>`.
   - Add starters: `web`, `data-jpa`, `data-redis`, `spring-session-data-redis`, `validation`, `flyway-core`, `flyway-database-postgresql`, `postgresql` (runtime), and `spring-boot-starter-test` (test).
2. **Configure `application.properties` & `application-prod.properties`:**
   - Set `spring.datasource.*`, `spring.jpa.hibernate.ddl-auto=validate`, `spring.flyway.enabled=true`, and `spring.session.store-type=redis`.
   - In `application-prod.properties`, externalize secrets via `${ENV_VAR}` and set `server.forward-headers-strategy=framework` plus `http-only=true`, `same-site=lax`, `secure=true` on session cookies.
3. **Create the Entry Point (`CasinoCoreApplication.java`):**
   - Annotate with `@SpringBootApplication` and `@EnableCaching`.
4. **Add Servlet Filters (`OncePerRequestFilter` + `Ordered`):**
   - Implement `CorrelationIdFilter` (`HIGHEST_PRECEDENCE + 10`) with regex header sanitization, `MDC.put`, and `MDC.remove` in `finally`.
   - Implement `RateLimitFilter` (`HIGHEST_PRECEDENCE + 30`) delegating to `RedisRateLimiterService` (fail-open on Redis errors, `429` JSON + `Retry-After` on exhaustion).
5. **Build the Layered Backend:**
   - **DTO:** `TransactionRequest` with `@NotNull` and `@Positive` on `BigDecimal amount`.
   - **Services:** `SessionService` (`@Transactional` creating `Account` + `INITIAL_GRANT` `WalletTransaction`) and `WalletService` (`@Cacheable` on `getBalance`, `@Transactional` + `@CacheEvict` on `processTransaction`).
   - **Controllers:** `SessionController` (`POST /api/sessions` with `request.changeSessionId()`) and `WalletController` (`GET /api/wallet/balance`, `POST /api/wallet/transactions` with `SessionAccountHelper.parseAccountId` and Redis `Idempotency-Key` lock/cache).
   - **Exception Handler:** `GlobalExceptionHandler` (`@ControllerAdvice`) mapping validation/domain exceptions to `400` and state conflicts to `409`.
6. **Verify:**
   - Run `mvn test` and test endpoints with `curl -c cookies.txt -X POST http://localhost:8080/api/sessions` followed by `curl -b cookies.txt http://localhost:8080/api/wallet/balance`.

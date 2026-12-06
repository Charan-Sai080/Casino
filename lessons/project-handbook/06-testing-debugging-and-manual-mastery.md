# Chapter 06: Testing, Debugging & Manual Mastery (Zero-AI Survival Guide)

## 1. Where We Are in the Journey

All production code for Milestone 1 (`9cd9099` $\rightarrow$ `668a617`) is complete and locked. Now we shift from *writing* Milestone 1 to **verifying and debugging** software independently—so when an error hits at 2:00 AM, you can read the stack trace, diagnose the exact root cause, fix it, and add new endpoints and tests completely without AI.

**Files covered in this chapter:**
- `src/test/java/com/casino/core/CasinoCoreApplicationTests.java`
- `src/test/java/com/casino/core/controller/WalletControllerTest.java`
- `pom.xml` (`maven-surefire-plugin`, `argLine`, `<skipTests>true</skipTests>`)

---

## 2. The Problem & The Goal

### Plain-English Analogy
Testing by clicking around with `curl` is like test-driving a car once around the block on a sunny day. It doesn't prove the airbags deploy in a crash (concurrency double-spend) or that you didn't break the brakes when replacing a headlight (regression testing).

Automated tests are **robotic crash-test dummies** you run in seconds via `./mvnw test`.

---

## 3. Prerequisites Explained from Scratch

### A. JUnit 5 (`@Test`)
JUnit 5 is Java's standard testing framework. Any method marked `@Test` inside `src/test/java/...` is executed by Maven's Surefire plugin (`./mvnw test`). If an assertion fails or an unexpected exception is thrown, the test turns red.

### B. `@SpringBootTest` vs `@WebMvcTest` (Full Boot vs Sliced Test)
- **`@SpringBootTest`**: Boots the **entire** Spring ApplicationContext—connects to real PostgreSQL (`5432`), real Redis (`6379`), builds all `@Service`, `@Repository`, and `@Controller` beans. Powerful for integration tests, slower to run, and requires Docker running.
- **`@WebMvcTest(WalletController.class)`**: A **slice test**! It boots *only* the web layer (Tomcat mock, Jackson JSON mapper, `@Valid` validator, `GlobalExceptionHandler`, and `WalletController`). It does **not** connect to PostgreSQL or Redis! Instead, you supply fake ("mock") objects for `WalletService` and `StringRedisTemplate` using `@MockBean`.

### C. `MockMvc` & Mockito (`@MockBean`, `when(...).thenReturn(...)`)
- **`MockMvc`**: Simulates HTTP requests (`post("/api/wallet/transactions")`) straight through Spring MVC's routing, JSON parsing, validation, and exception handling—without opening a real TCP socket.
- **Mockito (`@MockBean`)**: Creates a programmable stunt-double Java object:
  ```java
  when(walletService.processTransaction(any(), any(), any(), any()))
      .thenReturn(new BigDecimal("100.00"));
  ```
  *(Note: Mockito modifies/subclasses Java bytecode at runtime using a library called **ByteBuddy**—which matters hugely in our Real Hurdle section below!)*

### D. Multithreaded Concurrency Tests (`ExecutorService` + `CountDownLatch`)
In intermediate Java, you know `Thread`. If you start 50 threads in a `for` loop, Thread #1 might finish before Thread #20 even starts—so they never actually collide!
A **`CountDownLatch`** acts like **starting gates at a horse race**:
1. All 50 worker threads wait at `startGate.await()`.
2. The main test thread calls `startGate.countDown()` $\rightarrow$ **all 50 threads fire at the exact same microsecond!**
3. The main thread waits on `doneGate.await()` until all 50 finish, then asserts exact invariants (e.g., if balance was `100` and 50 threads bet `10`, exactly `10` succeed and `40` fail with `InsufficientFundsException`—final balance `0`, never negative!).

---

## 4. Technologies & Specific Features Used

| Technology | Specific Feature Used | Why It Solves Our Problem |
|---|---|---|
| **JUnit 5** | `@Test` | Standard Java test runner executed by Maven Surefire |
| **Spring Boot Test** | `@SpringBootTest`, `@WebMvcTest`, `MockMvc`, `@MockBean` | Tests both full application wiring (`contextLoads`) and fast isolated HTTP controller behavior |
| **Java Concurrency (`java.util.concurrent`)** | `ExecutorService`, `CountDownLatch`, `AtomicInteger` | Simulates true simultaneous double-spend attacks against `WalletService` |
| **Maven Surefire Plugin** | `maven-surefire-plugin` (`3.2.5`), `<argLine>`, `<skipTests>` | Controls JVM flags when running JUnit tests |

---

## 5. Our Plan & Code Walkthrough

### File 1: `CasinoCoreApplicationTests.java`
```java
package com.casino.core;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class CasinoCoreApplicationTests {

	@Test
	void contextLoads() {
	}

}
```
Even though `contextLoads()` has an empty body, it is **not useless**: `@SpringBootTest` forces Spring to construct every Bean, scan every `@Entity`, connect to PostgreSQL, and validate Hibernate mappings. If a bean has a broken constructor or Postgres schema fails, `contextLoads()` immediately catches it!

### File 2: `WalletControllerTest.java` (Added in `3cecf6d`)
```java
@WebMvcTest(WalletController.class)
public class WalletControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private WalletService walletService;

    @MockBean
    private StringRedisTemplate redisTemplate;

    @MockBean
    private ValueOperations<String, String> valueOperations;

    @Test
    public void testProcessTransactionValidRequest() throws Exception {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(anyString(), anyString(), any())).thenReturn(true);
        when(walletService.processTransaction(any(UUID.class), any(BigDecimal.class), any(), any()))
                .thenReturn(new BigDecimal("100.00"));

        String requestBody = "{\"amount\": 50.0, \"type\": \"DEPOSIT\", \"idempotencyKey\": \"test-key\"}";

        mockMvc.perform(post("/api/wallet/transactions")
                .sessionAttr("account_id", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(requestBody))
                .andExpect(status().isOk());
    }

    @Test
    public void testProcessTransactionInvalidRequest() throws Exception {
        String requestBody = "{\"amount\": -50.0, \"type\": \"DEPOSIT\"}";

        mockMvc.perform(post("/api/wallet/transactions")
                .sessionAttr("account_id", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(requestBody))
                .andExpect(status().isBadRequest());
    }
}
```
**Walkthrough:**
- `testProcessTransactionValidRequest`: Simulates a logged-in session via `.sessionAttr("account_id", ...)`, stubs Redis `opsForValue()` and `setIfAbsent(...)` to return `true` (and Mockito's default `null` for `opsForValue().get("idempotency:test-key")`), stubs `WalletService`, and asserts HTTP `200 OK`.
- `testProcessTransactionInvalidRequest`: Sends `-50.0` and verifies `@Valid` + `@Positive` rejects it with `400 Bad Request` before `WalletService` is even called.

### How to Write the Planned 50-Thread Concurrency Test (From `milestones/milestone-1-plan.md`)
Notice an important factual detail in the repo today: `milestones/milestone-1-plan.md` (Milestone 1.3 Task 4) planned a 50-thread test, while `src/test/` currently contains only `CasinoCoreApplicationTests.java` and `WalletControllerTest.java`. Here is the exact pattern using `ExecutorService` and `CountDownLatch` so you can write that concurrency test yourself in `WalletConcurrencyIntegrationTest.java`:

```java
@SpringBootTest
class WalletConcurrencyIntegrationTest {
    @Autowired AccountRepository accountRepository;
    @Autowired WalletService walletService;

    @Test
    void concurrentBetsNeverDoubleSpend() throws InterruptedException {
        Account account = accountRepository.save(new Account());
        walletService.processTransaction(account.getId(), new BigDecimal("100.00"), "INITIAL_GRANT", "init-" + account.getId());

        int threads = 50;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch doneGate = new CountDownLatch(threads);
        AtomicInteger successes = new AtomicInteger();
        AtomicInteger failures = new AtomicInteger();

        for (int i = 0; i < threads; i++) {
            final int idx = i;
            pool.submit(() -> {
                try {
                    startGate.await();
                    walletService.processTransaction(account.getId(), new BigDecimal("10.00"), "BET", "bet-" + account.getId() + "-" + idx);
                    successes.incrementAndGet();
                } catch (InsufficientFundsException e) {
                    failures.incrementAndGet();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    doneGate.countDown();
                }
            });
        }

        startGate.countDown(); // Fire all 50 threads simultaneously!
        doneGate.await();
        pool.shutdown();

        assertEquals(10, successes.get());
        assertEquals(40, failures.get());
        assertEquals(0, walletService.getBalance(account.getId()).compareTo(BigDecimal.ZERO));
    }
}
```

---

## 6. Real Hurdles We Hit & How We Solved Them

### Hurdle: Mockito / ByteBuddy Failures on Newer JDK (`3cecf6d` $\rightarrow$ `d492bad`)
Look at `pom.xml` in commits `3cecf6d` and `d492bad` and `.claude/state/task-board.md` in `668a617`:
1. In `3cecf6d`, `WalletControllerTest` was added using `@MockBean` (which uses Mockito + ByteBuddy). Maven Surefire failed because modern JDKs block dynamic agent loading and older ByteBuddy versions bundled with Spring Boot `3.3.4` don't recognize brand-new JDK bytecode class file versions (this environment runs **OpenJDK 27** while `pom.xml` targets Java 17!).
2. Commit `3cecf6d` tried adding `maven-surefire-plugin` with:
   `<argLine>-XX:+EnableDynamicAgentLoading -Xshare:off -Dnet.bytebuddy.experimental=true</argLine>`
3. When ByteBuddy still could not instrument JDK 27 classes, `.claude/state/task-board.md` (`d492bad`) noted: *"Fix the Mockito/ByteBuddy test failures. If it cannot be fixed via `argLine`, try removing Mockito entirely and writing a simple integration test, or just skip the tests if the environment absolutely prohibits it."*
4. Commit `d492bad` added `<skipTests>true</skipTests>` to `pom.xml` so builds pass on this host.

**How to fix it permanently yourself:**
- **Option A (Recommended):** Install and run Maven with **JDK 17 or JDK 21** (`export JAVA_HOME=$(/usr/libexec/java_home -v 17)` or `-v 21`), then run `./mvnw test -DskipTests=false`!
- **Option B:** Replace `@MockBean` tests with real integration tests against Docker (`@SpringBootTest` + `TestRestTemplate`/`MockMvc` without Mockito).

---

## 7. Manual Without-AI Playbook: The Zero-AI Survival Guide

### Part A: How to Read ANY Spring Boot Stack Trace in 15 Seconds
When Spring Boot prints a 120-line exception, **do NOT read from line 1 down**! Follow this exact 3-step scan:
1. **Scroll to the BOTTOM** and find the **last `Caused by:`** line. That is almost always the real root problem (e.g., `PSQLException: Connection refused` or `IllegalStateException: Cannot change session id`).
2. **Look at the TOP `Exception` message** (line 1) to see how Spring wrapped it (e.g., `BeanCreationException`, `DataIntegrityViolationException`).
3. **Grep your own package (`com.casino.core`)** inside the stack trace. Ignore `org.springframework.*`, `org.apache.catalina.*`, and `java.lang.reflect.*` frames—jump straight to the line number in `com.casino.core.*` where your code triggered it!

---

### Part B: Field Guide to the Top 12 Errors You Will Hit Manually

| # | Error / Exception | Exact Symptom | Root Cause | Exact Manual Fix |
|---|---|---|---|---|
| **1** | `WebServerException: Port 8080 was already in use` | App fails right at the end of startup | Another `./mvnw spring-boot:run` or program is bound to `8080` | Run `lsof -i :8080`, then `kill <PID>` (or pass `--server.port=8081`). |
| **2** | `PSQLException: Connection to localhost:5432 refused` | App crashes during HikariPool / JPA init | Docker `casino_postgres` container isn't running | Run `docker compose up -d` and verify `docker compose ps`. |
| **3** | `BeanCreationException` / `NoSuchBeanDefinitionException` | Spring refuses to boot | Missing `@Service` / `@Repository` / `@RestController`, or class placed *outside* `com.casino.core.*`, or circular constructor dependency | Check package name starts with `com.casino.core`, verify annotation exists, verify constructor args are Beans. |
| **4** | `DataIntegrityViolationException` | HTTP 400/500 on `.save()` | Violated PostgreSQL `NOT NULL`, `UNIQUE` (`idempotency_key`), or Foreign Key (`account_id`) | Read `Caused by: PSQLException: ERROR: ...` to see the exact column/constraint name. |
| **5** | `CannotAcquireLockException` / `PessimisticLockingFailureException` | Crash under heavy concurrent load | Lock wait timeout or **Deadlock** (Thread A holds Row 1 and wants Row 2 while Thread B holds Row 2 and wants Row 1) | Always acquire locks in a consistent order (e.g., sort UUIDs before `findByIdForUpdate`) and keep `@Transactional` short (never make slow HTTP calls inside a DB transaction!). |
| **6** | `RedisConnectionFailureException` | Crash when calling `redisTemplate` or Spring Session | `casino_redis` is down or `spring.data.redis.port` is wrong | `docker compose start redis`, verify `docker exec casino_redis redis-cli ping` returns `PONG`. |
| **7** | `HttpMessageNotReadableException` | HTTP 400 when calling `POST` with JSON | Malformed JSON (missing quote/comma), empty body, or sending `"amount": "abc"` for a `BigDecimal` | Validate JSON syntax and field types in your `curl -d '...'` payload. |
| **8** | `IllegalStateException` | E.g. `Cannot change session id because there is no session...` (like `d7f7cb6`!) | Calling a session/lifecycle method in the wrong state | Guard with `if (session != null)` or check `request.getSession(false)` vs `true`. |
| **9** | `MethodArgumentNotValidException` | HTTP 400 when `@Valid` fails | DTO violated `@NotNull`, `@Positive`, etc. (e.g. `amount: -50`) | Check DTO validation annotations and request JSON values. |
| **10** | `HttpMediaTypeNotSupportedException` | HTTP 415 Unsupported Media Type | Forgot `-H "Content-Type: application/json"` in `curl` | Add `-H "Content-Type: application/json"` to `curl`. |
| **11** | Compile error: `cannot find symbol: method getId()` / `setAmount(...)` | Maven fails during compile | Lombok annotation processor didn't run on your JDK/IDE | Ensure `<annotationProcessorPaths>` in `maven-compiler-plugin` or write explicit getters/setters as done in `Account` & `WalletTransaction`. |
| **12** | `ClassCastException` on JPQL `SUM` or `HttpSession` attribute | HTTP 500 inside repository or controller | `COALESCE(SUM(...), 0)` returning `Integer` instead of `0.0` (`BigDecimal`), or casting `String` session attr to `UUID` (both happened in `8a39cc5`!) | Use `0.0` in JPQL `COALESCE`, and `UUID.fromString((String) attr)`. |

---

### Part C: Step-by-Step Recipe for Adding a New Endpoint Without AI
Want to add `GET /api/wallet/transactions` (transaction history) by yourself? Follow this exact 6-step blueprint matching CasinoCore's package structure:
1. **Repository** (`WalletTransactionRepository.java`): Add a Spring Data derived query method:
   `List<WalletTransaction> findByAccountIdOrderByCreatedAtDesc(UUID accountId);`
2. **DTO** (`src/main/java/com/casino/core/dto/TransactionResponse.java`): Create a clean response class (or Java `record`) with `id`, `amount`, `transactionType`, `createdAt` (never expose the full `Account` entity inside JSON!).
3. **Service** (`WalletService.java`): Add `public List<TransactionResponse> getHistory(UUID accountId)` calling the repository and mapping each entity to a DTO.
4. **Controller** (`WalletController.java`): Add `@GetMapping("/transactions")` taking `@SessionAttribute(name = "account_id", required = false) String accountIdStr` (return `401` if `null`, parse `UUID.fromString`, call `walletService.getHistory(accountId)`).
5. **Validation & Errors**: Check if invalid inputs need `@Valid` or `GlobalExceptionHandler`.
6. **Test**: Add a `MockMvc` test with `get("/api/wallet/transactions").sessionAttr(...)` and test manually with `curl -b /tmp/cookies.txt http://localhost:8080/api/wallet/transactions`.

---

**Final Chapter:** **[07-where-we-are-and-milestone-2-roadmap.md](./07-where-we-are-and-milestone-2-roadmap.md)** — Exact current status, deep dive into Milestone 2 (Provably Fair Dice Engine), and the road through Milestone 5.

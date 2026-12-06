# CasinoCore Engineering Handbook: From Level 0 to Distributed Backend Mastery

Welcome to the **CasinoCore Engineering Handbook**. This 8-part book series documents every single concept, file, architecture decision, bug, reviewer rejection, and terminal command behind **CasinoCore**—from an empty folder (`9cd9099`) to a fully hardened, locked Milestone 1 (`668a617`) and the Milestone 2 blueprint.

---

## Who This Handbook Is For

You do **not** need prior experience with Spring Boot, Maven, Docker, PostgreSQL, Redis, HTTP cookies, Spring AOP proxies, or distributed locking.

This handbook assumes you know only:
- **Basic HTML & CSS** (you know what a web browser is and how pages talk to servers)
- **Intermediate Java** (classes, interfaces, generics, collections like `Map`/`List`, exceptions, `BigDecimal`, `UUID`, basic threads)

Every new backend or distributed-systems concept is introduced from **Level 0** by anchoring it to plain Java you already know (for example: comparing a Spring Bean to `new MyClass()`, a Redis hash to a network-shared `ConcurrentHashMap`, or a Spring AOP proxy to a wrapper class around your Java class).

---

## How to Read These Books

Read the chapters in order (`01` through `07`). Every chapter follows the exact same 7-part structure so you always know where you are and how to practice manually:

1. **Where We Are in the Journey** — Exact git commits and project milestone context.
2. **The Problem & The Goal** — Plain-English analogy plus the exact engineering problem.
3. **Prerequisites Explained from Scratch** — Every non-Java concept unpacked from zero.
4. **Technologies & Specific Features Used** — Which exact feature we picked and *why*.
5. **Our Plan & Code Walkthrough** — Line-by-line reading of our real CasinoCore files.
6. **Real Hurdles We Hit & How We Solved Them** — Actual bugs, reviewer rejections, and git diffs from our repository.
7. **Manual Without-AI Playbook** — Exact shell, SQL, Redis, Maven, and `curl` commands so you can build and debug everything yourself without AI.

---

## The 8 Books in This Handbook

| # | Book | What You Will Master | Key Commits Covered |
|---|---|---|---|
| **0** | **[README.md](./README.md)** (This Index) | Chronological timeline & Master Technology Matrix | `9cd9099` $\rightarrow$ `668a617` |
| **1** | **[01-level-0-foundation-and-setup.md](./01-level-0-foundation-and-setup.md)** | Plain Java `main()` to Spring Boot, Maven (`pom.xml`), Docker Compose (`postgres`, `redis`, `rabbitmq`), IoC/Beans, Embedded Tomcat | `9cd9099`, `68ea88b`, `a9d6961` |
| **2** | **[02-database-entities-and-ledger-design.md](./02-database-entities-and-ledger-design.md)** | Why `double` fails for money, Double-Entry/Immutable Ledgers, PostgreSQL types & constraints, JPA/Hibernate `@Entity`, Lombok pitfalls | `5756124`, `b01c9c4`, `91b92bc` |
| **3** | **[03-anonymous-distributed-sessions.md](./03-anonymous-distributed-sessions.md)** | HTTP statelessness, `HttpOnly` cookies, `HttpSession`, Spring Session + Redis, fixing `IllegalStateException` & duplicate POM deps | `7b32bc1`, `d7f7cb6`, `2841151` |
| **4** | **[04-wallet-concurrency-and-double-spend.md](./04-wallet-concurrency-and-double-spend.md)** | Race conditions & double-spend attacks, `@Transactional`, ACID, PostgreSQL `SELECT ... FOR UPDATE`, DTO validation, `@ControllerAdvice` | `d240a97`, `8a39cc5` |
| **5** | **[05-caching-idempotency-and-hardening.md](./05-caching-idempotency-and-hardening.md)** | Redis `SET NX EX` idempotency, Cache-Aside (`@Cacheable`/`@CacheEvict`), Degraded Mode fallback, Spring AOP proxy bypass, 1-min vs 24-hr idempotency bypass, bet/withdrawal negation | `b292fb5`, `0d6dc93`, `3cecf6d`, `d492bad`, `668a617` |
| **6** | **[06-testing-debugging-and-manual-mastery.md](./06-testing-debugging-and-manual-mastery.md)** | `@SpringBootTest`, `@WebMvcTest` + `MockMvc`, multithreaded concurrency tests, JDK 27 ByteBuddy/Mockito issue, reading stack traces, Top 12 Errors Field Guide, Zero-AI feature recipe | All tests & `pom.xml` |
| **7** | **[07-where-we-are-and-milestone-2-roadmap.md](./07-where-we-are-and-milestone-2-roadmap.md)** | Current project state, Milestone 2 Provably Fair Dice (`SecureRandom`, SHA-256, `HMAC-SHA256`, house edge math, atomic settlement), Milestones 3–5 roadmap | `HEAD` (`668a617`) + `milestones/milestone-2-plan.md` |

---

## Complete Chronological Timeline of CasinoCore

All 23 commits in the repository (all committed on `2026-09-29`, ordered chronologically from earliest to `HEAD`):

| Step | Commit | Type | Summary & Milestone Phase |
|---|---|---|---|
| 1 | `9cd9099` | Init | **Initial commit**: Added `requirements.md` (3,122 lines), `docker-compose.yml` (Postgres 16, Redis 7, RabbitMQ 3-management), `.gitignore`. |
| 2 | `68ea88b` | Docs | Added `README.md` with project vision, architecture summary, and virtual-credits disclaimer. |
| 3 | `a9d6961` | Setup | Initialized Spring Boot skeleton (`pom.xml`, `mvnw`, `CasinoCoreApplication.java`, `application.properties`, `CasinoCoreApplicationTests.java`). *(Note: initially generated with Boot `4.1.1` and `*-webmvc` / `*-test` starter names.)* |
| 4 | `5756124` | Feat | **Task 1 (M1.1)**: Created `Account`, `WalletTransaction`, `AccountRepository`, `WalletTransactionRepository`, Postgres settings in `application.properties`, and `.claude/state/` tracking files. |
| 5 | `b01c9c4` | Fix | **Task 1 Revision 1**: Fixed Reviewer feedback—replaced `@Data` with `@Getter`/`@Setter`/`@EqualsAndHashCode(onlyExplicitlyIncluded = true)`, added `precision = 19, scale = 4`, `nullable = false`, `unique = true`, `@CreationTimestamp`, `updatable = false`. |
| 6 | `91b92bc` | Docs | Exposed `milestones/milestones.md`, `milestones/milestone-1-plan.md`, and `progress/progress.md` to public folders. |
| 7 | `7b32bc1` | Feat | **Task 2 (M1.2)**: Added `spring-session-data-redis` to `pom.xml`, Redis session properties, and initial `SessionController`. |
| 8 | `d77b46e` | Docs | Updated progress and task board after initial Task 2 implementation. |
| 9 | `d7f7cb6` | Fix | **Task 2 Revision 1**: Extracted `SessionService` (`@Service` + `@Transactional`), checked existing session, fixed `pom.xml` parent to Spring Boot `3.3.4` and `spring-boot-starter-web`—but introduced 6 duplicate `spring-boot-starter-test` blocks and unconditional `request.changeSessionId()`. |
| 10 | `85f23b1` | Docs | Cleaned up task board after Task 2 Revision 1. |
| 11 | `2841151` | Fix | **Task 2 Revision 2**: Guarded `request.changeSessionId()` with `if (session != null)` to fix `IllegalStateException`, and removed the 5 extra `spring-boot-starter-test` duplicates in `pom.xml`. |
| 12 | `eb9e17a` | Docs | Updated task boards for Task 2 Revision 2 completion. |
| 13 | `d240a97` | Feat | **Task 3 (M1.3)**: Implemented `WalletController`, `WalletService`, `TransactionRequest`, `InsufficientFundsException`, `AccountRepository.findByIdForUpdate` (`PESSIMISTIC_WRITE`), and `WalletTransactionRepository.getBalanceForAccount`. |
| 14 | `8a39cc5` | Fix | **Task 3 Revision 1**: Fixed 5 edge cases—`@SessionAttribute` instead of `HttpSession`, `UUID.fromString`, `amount != null` check, `COALESCE(SUM(t.amount), 0.0)`, and `@ResponseStatus(HttpStatus.BAD_REQUEST)` on `InsufficientFundsException`. |
| 15 | `191c53a` | Docs | Updated progress and task boards after Task 3 approval. |
| 16 | `b292fb5` | Feat | **Task 4 (M1.4)**: Added `@EnableCaching`, `@Cacheable` & `@CacheEvict` on `WalletService`, and Redis `Idempotency-Key` get/set caching in `WalletController`. |
| 17 | `0f78441` | Docs | Marked Task 4 implemented in progress and task boards. |
| 18 | `0d6dc93` | Fix | **Task 4 Revision 1**: Added `try/catch` + SLF4J logging + `NumberFormatException` handling in `WalletController` for Redis Degraded Mode resilience. |
| 19 | `9a7c3fd` | Docs | Marked Task 4 Revision 1 verified. |
| 20 | `3cecf6d` | Fix | **Task 5 (Hardening)**: Switched to atomic `setIfAbsent` (`SET NX EX`), added `GlobalExceptionHandler` (`@ControllerAdvice`), fixed AOP self-invocation bypass in `WalletService`, added `@Valid`/`@NotNull`/`@Positive` on `TransactionRequest`, added `WalletControllerTest` and Surefire `argLine`. |
| 21 | `6b126fc` | Docs | Updated progress and task boards for Task 5. |
| 22 | `d492bad` | Fix | **Task 5 Revision 1**: Fixed 24-hr `idempotency:<key>` vs 1-min `lock:<key>` bypass in `WalletController`, negated `amount` for `BET`/`WITHDRAWAL` in `WalletService`, and added `<skipTests>true</skipTests>` in `pom.xml` for local JDK/ByteBuddy compatibility. |
| 23 | `668a617` | Docs | **HEAD**: Locked Milestone 1 (100% Complete & Hardened) in task boards; `progress/progress.md` and `milestones/milestone-2-plan.md` stand ready for Milestone 2 Architecture. |

---

## Master Technology & Feature Matrix

Every technology currently in CasinoCore, the exact feature we rely on, the problem it solves, and the exact file(s) where it lives:

| Technology | Specific Feature Used | Exact Problem Solved in CasinoCore | Exact File(s) Where It Lives |
|---|---|---|---|
| **Java 17 & BigDecimal** | `BigDecimal`, `UUID`, `Instant`, `String` | Prevents IEEE-754 floating-point rounding bugs in money; prevents sequential ID guessing | `pom.xml`, `Account.java`, `WalletTransaction.java`, `WalletService.java` |
| **Maven** | `pom.xml`, `spring-boot-starter-parent` (`3.3.4`), `mvnw`, `maven-surefire-plugin` | Downloads libraries, manages compatible versions, compiles Java, runs/packages app | `pom.xml`, `mvnw`, `mvnw.cmd`, `.mvn/wrapper/maven-wrapper.properties` |
| **Docker & Docker Compose** | Multi-container local stack (`postgres:16`, `redis:7`, `rabbitmq:3-management`), named volumes | Runs Postgres, Redis, and RabbitMQ identically on every dev machine with one command | `docker-compose.yml` |
| **Spring Boot Web** | `@SpringBootApplication`, `@RestController`, `@RequestMapping`, `@PostMapping`, `@RequestBody`, `@RequestHeader`, Jackson JSON | Maps HTTP URLs and JSON bodies straight into Java method parameters and responses via embedded Tomcat | `CasinoCoreApplication.java`, `SessionController.java`, `WalletController.java`, `TransactionRequest.java` |
| **Spring IoC & DI** | `@Service`, `@Repository`, constructor injection | Creates and wires singletons automatically without manual `new` wiring | `SessionService.java`, `WalletService.java`, `SessionController.java`, `WalletController.java` |
| **PostgreSQL** | `UUID` PKs, `NUMERIC(19,4)`, `NOT NULL`, `UNIQUE`, FK `account_id`, `SELECT ... FOR UPDATE` | Source of truth for accounts and immutable financial ledger; row-level serialization prevents double-spend | `application.properties`, `Account.java`, `WalletTransaction.java`, `AccountRepository.java` |
| **Spring Data JPA / Hibernate** | `@Entity`, `@Table`, `@ManyToOne`, `@JoinColumn`, `@CreationTimestamp`, `JpaRepository`, `@Query`, `@Lock(PESSIMISTIC_WRITE)` | Maps Java objects to SQL tables and translates repository method calls into parameterized SQL | `Account.java`, `WalletTransaction.java`, `AccountRepository.java`, `WalletTransactionRepository.java` |
| **Lombok** | `@Getter`, `@Setter`, `@NoArgsConstructor`, `@AllArgsConstructor`, `@Builder`, `@EqualsAndHashCode(onlyExplicitlyIncluded = true)` | Eliminates boilerplate while avoiding JPA lazy-loading `equals/hashCode` crashes | `Account.java`, `WalletTransaction.java` |
| **Spring Session + Redis** | `spring-session-data-redis`, `spring.session.store-type=redis`, `HttpSession`, `@SessionAttribute`, `request.changeSessionId()` | Stores anonymous session $\rightarrow$ `account_id` mapping in shared Redis with `HttpOnly` cookies so multiple servers share logins | `pom.xml`, `application.properties`, `SessionController.java`, `WalletController.java` |
| **Spring Transaction Management** | `@Transactional` | Ensures lock acquisition, balance check, and ledger insert commit together or roll back together on `RuntimeException` | `SessionService.java`, `WalletService.java` |
| **Spring Cache + Redis** | `@EnableCaching`, `@Cacheable`, `@CacheEvict` | Cache-Aside pattern for fast `getBalance` reads and automatic cache invalidation on writes | `CasinoCoreApplication.java`, `WalletService.java` |
| **Redis StringRedisTemplate** | `opsForValue().get()`, `set(..., 24, TimeUnit.HOURS)`, atomic `setIfAbsent(..., Duration.ofMinutes(1))` | Prevents duplicate processing on network retries and concurrent identical requests (`SET NX EX` lock + 24h result cache), with Degraded Mode fallback | `WalletController.java` |
| **Jakarta Bean Validation** | `@Valid`, `@NotNull`, `@Positive` | Rejects null or negative/zero amounts at the controller boundary with HTTP 400 before touching DB/locks | `TransactionRequest.java`, `WalletController.java` |
| **Spring Error Handling** | `@ControllerAdvice`, `@ExceptionHandler`, `@ResponseStatus` | Translates Java exceptions (`InsufficientFundsException`, `IllegalArgumentException`, `DataIntegrityViolationException`) into clean HTTP 400 responses | `GlobalExceptionHandler.java`, `InsufficientFundsException.java` |
| **JUnit 5 & Spring Test** | `@SpringBootTest`, `@WebMvcTest`, `MockMvc`, `@MockBean` | Tests Spring context loading and HTTP controller behavior (validation, Redis/service mocking) | `CasinoCoreApplicationTests.java`, `WalletControllerTest.java` |

---

**Ready to start?** Open **[01-level-0-foundation-and-setup.md](./01-level-0-foundation-and-setup.md)**.

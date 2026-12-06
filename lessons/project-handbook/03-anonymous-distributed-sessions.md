# Chapter 03: Anonymous Distributed Sessions

## 1. Where We Are in the Journey

We now have PostgreSQL tables `accounts` and `wallet_transactions` ready. Next, we need a way for any visitor to open CasinoCore and **immediately get an anonymous account**—with zero signup form—and keep that exact same account across page refreshes, tab closes, and even **multiple backend servers**.

**Commits covered in this chapter:**
- `7b32bc1` — *feat: Implement anonymous distributed sessions using Redis*
- `d77b46e` — *docs: Update progress and task board after Task 2 completion*
- `d7f7cb6` — *fix: Address Reviewer feedback for Distributed Sessions*
- `85f23b1` — *docs: Clean up task board after Task 2 fixes*
- `2841151` — *fix: Resolve IllegalStateException and POM duplicates in Session feature*
- `eb9e17a` — *docs: Update task board for Task 2 Revision 2*

---

## 2. The Problem & The Goal

### Plain-English Analogy
Imagine checking your coat at a restaurant. The attendant gives you a numbered paper ticket (`SESSION=abc123...`). You don't carry your coat around in your pocket; you just show the ticket next time you return, and the attendant looks up Ticket `#abc123` in their rack to find your exact coat (`account_id`).

Now imagine the restaurant expands and hires **three** coat-check attendants (Server 1, Server 2, Server 3) behind a load balancer. If Attendant 1 writes *"Ticket #abc123 = Account 550e..."* inside their *own private notebook* (JVM RAM), then when you walk up to Attendant 2 on your next HTTP request, Attendant 2 has no idea who `#abc123` is!

So all three attendants must share **one lightning-fast central whiteboard**: **Redis**.

### The Exact Technical Problems
1. **HTTP is stateless**: Every HTTP request arrives cold—the server forgets who you were 10 milliseconds ago unless the browser sends a token (a **Cookie**).
2. **Browser cannot hold the `account_id` directly as trust**: If a browser simply sent `X-Account-Id: <uuid>` or stored `balance: 10000` in a cookie, any user could open Chrome DevTools and edit their cookie to someone else's `account_id` or give themselves 999,999 credits!
3. **In-memory JVM sessions break horizontal scaling**: Standard Tomcat `HttpSession` stores session data in a `ConcurrentHashMap` inside that single Java process's memory. Restarting the server or scaling to 2+ containers wipes or splits sessions.

---

## 3. Prerequisites Explained from Scratch

### A. HTTP Cookies (`Set-Cookie`, `Cookie`, `HttpOnly`)
Cookies are small key-value strings stored by your browser and attached automatically to matching requests:
1. Browser sends `POST /api/sessions` (no cookie yet).
2. Server responds with an HTTP header:
   `Set-Cookie: SESSION=ZWNj...; Path=/; HttpOnly; SameSite=Lax`
3. Browser automatically saves `SESSION=...` and attaches `Cookie: SESSION=ZWNj...` on every future request to `localhost:8080`.
- **`HttpOnly`**: JavaScript (`document.cookie`) **cannot read** this cookie! Even if an XSS (Cross-Site Scripting) bug ever occurred, attacker JS cannot steal the session token.

### B. `HttpSession` vs Spring Session (`spring-session-data-redis`)
In standard Java Servlets, `HttpSession` is an interface representing a per-user map (`session.setAttribute("account_id", uuid)` and `session.getAttribute("account_id")`).

Normally, Tomcat stores that map in your server's RAM. When you add **`spring-session-data-redis`** to `pom.xml` and set `spring.session.store-type=redis`, Spring intercepts every `request.getSession()` call via a Servlet Filter (`SessionRepositoryFilter`) and **transparently redirects `HttpSession` reads and writes to Redis**! Your controller code still calls normal `HttpSession` methods, and Spring handles:
- Generating cryptographically random session IDs (Base64-encoded UUIDs in the `SESSION` cookie)
- Saving session attributes in Redis as a Hash (`spring:session:sessions:<id>`)
- Setting a Redis **TTL** (Time-To-Live, default 30 minutes / 1800 seconds) so abandoned sessions auto-expire

### C. Redis as a Network-Shared `Map`
If you know `HashMap<String, String>` in Java, you already understand 80% of Redis!
- **Redis** is an ultra-fast, in-memory key-value database running on port `6379`.
- Unlike a Java `HashMap` inside one JVM, Redis runs in its own container (`casino_redis`), so 10 Java backend instances can all read/write the exact same keys in < 1 millisecond.
- Redis **Hashes** (like a Java `Map<String, Map<String, Object>>`) store all attributes of one `HttpSession` under a key like `spring:session:sessions:<sessionId>`.

### D. Spring `@RestController`, `@Service`, `@RequestMapping`, `@PostMapping`
- **`@RestController`**: Marks a class as an HTTP endpoint handler whose return values are automatically serialized to JSON.
- **`@RequestMapping("/api/sessions")`**: Base URL path for all methods in this controller.
- **`@PostMapping`**: Triggers this method when an HTTP `POST` request hits `/api/sessions`.
- **`@Service`**: Marks a business-logic bean where database `@Transactional` boundaries belong (keeping controllers thin and focused purely on HTTP).

---

## 4. Technologies & Specific Features Used

| Technology | Specific Feature Used | Why It Solves Our Problem |
|---|---|---|
| **Spring Session Data Redis** | `spring-session-data-redis`, `spring.session.store-type=redis` | Hijacks standard `HttpSession` seamlessly; issues `HttpOnly` `SESSION` cookies and stores session attributes in shared Redis |
| **Redis** | Redis Hash (`spring:session:sessions:*`) + TTL | Shared across all backend instances; automatic memory cleanup via TTL expiration |
| **Spring Web MVC** | `@RestController`, `HttpServletRequest`, `HttpSession`, `ResponseEntity` | Handles `POST /api/sessions`, checks existing sessions, rotates session IDs against fixation attacks |
| **Spring `@Service` + `@Transactional`** | `SessionService.createSessionAccount()` | Keeps DB transaction boundaries out of the HTTP controller |

---

## 5. Our Plan & Code Walkthrough

### Step 1: Configuration in `pom.xml` & `application.properties`
In `pom.xml` (`7b32bc1`):
```xml
<dependency>
    <groupId>org.springframework.session</groupId>
    <artifactId>spring-session-data-redis</artifactId>
</dependency>
```
In `src/main/resources/application.properties` (`7b32bc1`):
```properties
spring.session.store-type=redis
spring.data.redis.host=localhost
spring.data.redis.port=6379
```

### Step 2: `SessionService.java` (`src/main/java/com/casino/core/service/SessionService.java`)
```java
@Service
public class SessionService {

    private final AccountRepository accountRepository;

    public SessionService(AccountRepository accountRepository) {
        this.accountRepository = accountRepository;
    }

    @Transactional
    public Account createSessionAccount() {
        Account account = new Account();
        return accountRepository.save(account);
    }
}
```
Notice how clean this is: `SessionService` owns the `@Transactional` database write (`accountRepository.save(account)`), returning the persisted `Account` with its newly generated `UUID id`.

### Step 3: `SessionController.java` (`src/main/java/com/casino/core/controller/SessionController.java`)
```java
@RestController
@RequestMapping("/api/sessions")
public class SessionController {

    private final SessionService sessionService;

    public SessionController(SessionService sessionService) {
        this.sessionService = sessionService;
    }

    @PostMapping
    public ResponseEntity<Map<String, String>> createSession(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null && session.getAttribute("account_id") != null) {
            return ResponseEntity.ok(Map.of("message", "Session already exists"));
        }

        Account account = sessionService.createSessionAccount();
        
        if (session != null) {
            request.changeSessionId();
        }
        session = request.getSession(true);
        session.setAttribute("account_id", account.getId().toString());

        Map<String, String> response = new HashMap<>();
        response.put("account_id", account.getId().toString());
        response.put("message", "Session created successfully");

        return ResponseEntity.ok(response);
    }
}
```
**Line-by-line walkthrough:**
1. `request.getSession(false)`: Checks if the incoming request already has a valid `SESSION` cookie backed by Redis—**without** creating a new empty session if none exists (`false`).
2. `if (session != null && session.getAttribute("account_id") != null)`: If the user already has an authenticated anonymous session, don't overwrite it or create duplicate accounts—just return `"Session already exists"`.
3. `sessionService.createSessionAccount()`: Creates a new `Account` row in PostgreSQL.
4. `if (session != null) { request.changeSessionId(); }`: If there was an unauthenticated pre-existing session (without `account_id`), rotate its session ID to prevent **Session Fixation** attacks!
5. `session = request.getSession(true)`: Gets (or creates, since `true`) the Redis-backed `HttpSession`.
6. `session.setAttribute("account_id", account.getId().toString())`: Stores the UUID *as a `String`* inside Redis! *(Remember this detail—it caused a real bug in Chapter 04 when someone tried `(UUID) session.getAttribute("account_id")`!)*

---

## 6. Real Hurdles We Hit & How We Solved Them

Task 2 took **three iterations** (`7b32bc1` $\rightarrow$ `d7f7cb6` $\rightarrow$ `2841151`) to get clean! Here is the exact history from git:

### Hurdle 1: Controller Calling Repository Directly + Missing Session Check (`7b32bc1` $\rightarrow$ `d7f7cb6`)
In `7b32bc1`, `SessionController` injected `AccountRepository` directly and did:
```java
public ResponseEntity<Map<String, String>> createSession(HttpSession session) {
    Account account = new Account();
    account = accountRepository.save(account);
    session.setAttribute("account_id", account.getId().toString());
    ...
}
```
**Problems:**
1. Calling `POST /api/sessions` twice created **two different accounts** and silently overwrote the session!
2. No `@Service` / `@Transactional` layer separating web logic from DB logic.
3. Also, `pom.xml` still had broken Boot `4.1.1` / `spring-boot-starter-webmvc`.

In `d7f7cb6`, the code was refactored to extract `SessionService`, check `existingSession`, and fix `pom.xml` to Boot `3.3.4` + `spring-boot-starter-web`... **which accidentally introduced TWO new bugs!**

### Hurdle 2: `IllegalStateException` from Unconditional `request.changeSessionId()` (`d7f7cb6` $\rightarrow$ `2841151`)
Look at what `d7f7cb6` wrote in `SessionController.java`:
```java
HttpSession existingSession = request.getSession(false);
if (existingSession != null && existingSession.getAttribute("account_id") != null) { ... }

Account account = sessionService.createSessionAccount();

request.changeSessionId();            // <-- BOOM if existingSession was null!
HttpSession session = request.getSession(true);
```
When a brand-new user arrives with **no cookie**, `existingSession` is `null`. Calling `request.changeSessionId()` when there is no existing session throws:
`java.lang.IllegalStateException: Cannot change session id because there is no session associated with this request.`

**The Fix (`2841151`):**
Per Reviewer Feedback in `.claude/state/task-board.md` (`2841151`):
```java
if (session != null) {
    request.changeSessionId();
}
session = request.getSession(true);
```
Only rotate the session ID if a prior session actually existed; otherwise create the fresh session cleanly with `request.getSession(true)`.

### Hurdle 3: Six Duplicate `spring-boot-starter-test` Entries in `pom.xml` (`d7f7cb6` $\rightarrow$ `2841151`)
When `d7f7cb6` did a search-and-replace turning all 6 `spring-boot-starter-*-test` artifacts from `a9d6961` into `spring-boot-starter-test`, `pom.xml` ended up containing **six identical copies** of:
```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-test</artifactId>
    <scope>test</scope>
</dependency>
```
**The Fix (`2841151`):** Deleted the 5 redundant blocks, leaving a single clean `spring-boot-starter-test` dependency.

---

## 7. Manual Without-AI Playbook

### 1. Test Anonymous Session Creation & Cookie Persistence with `curl`
With Docker (`postgres` + `redis`) and Spring Boot running on `8080`:

```bash
# 1. Create a session and save the returned Set-Cookie into cookies.txt (-c)
#    -i prints response headers so you can inspect Set-Cookie directly!
curl -i -c /tmp/cookies.txt -X POST http://localhost:8080/api/sessions
```
Look at the `Set-Cookie:` header in the output:
- `SESSION=...; Path=/; HttpOnly; SameSite=Lax`
Look at the JSON body:
- `{"account_id":"<uuid>","message":"Session created successfully"}`

Now send the cookie back (`-b`):
```bash
# 2. Call POST /api/sessions again WITH the saved cookie
curl -i -b /tmp/cookies.txt -X POST http://localhost:8080/api/sessions
```
Expected response: `{"message":"Session already exists"}` (no second account created!).

### 2. Inspect the Live Session Inside Redis (`redis-cli`)
```bash
docker exec -it casino_redis redis-cli
```
Inside the `127.0.0.1:6379>` prompt:
```text
# List all keys in Redis
KEYS *

# Check the data type of a Spring Session hash key
TYPE spring:session:sessions:<paste-session-id>

# Read every field stored in that session hash (including sessionAttr:account_id!)
HGETALL spring:session:sessions:<paste-session-id>

# Check how many seconds remain before auto-expiration
TTL spring:session:sessions:<paste-session-id>
```
Type `exit` to leave `redis-cli`.

### 3. Check for Duplicate or Broken Maven Dependencies
```bash
# Print the full dependency tree
./mvnw dependency:tree

# Validate pom.xml syntax and dependency resolution without running tests
./mvnw validate
```

### Self-Check Exercise
1. Run `POST /api/sessions` with `curl -c /tmp/cookies.txt`, then open `psql` (`SELECT * FROM accounts;`) and `redis-cli` (`KEYS spring:session:*`). Match the `account_id` in Redis `HGETALL` to the row `id` in PostgreSQL!
2. Delete the key in Redis (`DEL spring:session:sessions:<id>`) and re-run `curl -b /tmp/cookies.txt -X POST http://localhost:8080/api/sessions`. What happens? *(Because Redis no longer knows the cookie, Spring treats it as a new visitor and creates a new session/account.)*

---

**Next Chapter:** **[04-wallet-concurrency-and-double-spend.md](./04-wallet-concurrency-and-double-spend.md)** — Protecting virtual money against simultaneous double-spend attacks using `@Transactional` and PostgreSQL `SELECT ... FOR UPDATE`.

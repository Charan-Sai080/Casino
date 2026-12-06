# Chapter 01: Level 0 Foundation & Project Setup

## 1. Where We Are in the Journey

We are at **Day 1, Hour 0** of CasinoCore—starting from an empty directory and building the infrastructure and application skeleton before writing a single database table or API endpoint.

**Commits covered in this chapter:**
- `9cd9099` — *Initial commit: Add requirements and Docker infrastructure* (`requirements.md`, `docker-compose.yml`, `.gitignore`)
- `68ea88b` — *docs: Add professional README for recruiter showcase* (`README.md`)
- `a9d6961` — *chore: Initialize Spring Boot application skeleton* (`pom.xml`, `mvnw`, `CasinoCoreApplication.java`, `application.properties`, `CasinoCoreApplicationTests.java`)
- *(Preview of `pom.xml` fix in `d7f7cb6` where the initial Spring Boot version mistake was caught and corrected.)*

---

## 2. The Problem & The Goal

### Plain-English Analogy
Imagine opening a physical restaurant. Before you cook a single dish (write game or wallet logic), you need three things:
1. **A blueprint** telling everyone what kind of restaurant this is (`requirements.md`).
2. **Kitchen appliances**—a walk-in freezer for permanent ingredients (PostgreSQL), a counter-top prep tray for fast access (Redis), and a ticket printer for kitchen orders (RabbitMQ)—all plugged in and running (`docker-compose.yml`).
3. **A restaurant building with electricity and plumbing wired up** so when customers walk up to the door (HTTP requests on port `8080`), someone answers (`Spring Boot` + `pom.xml`).

### The Exact Technical Problem
In plain Java, you write a `public static void main(String[] args)` method, run it, it prints to the console, and it exits. That cannot:
- Listen permanently on a network port (`8080`) for browser/API HTTP requests.
- Parse JSON strings into Java objects automatically.
- Download and manage third-party Java `.jar` libraries (PostgreSQL driver, Redis client, web server).
- Run PostgreSQL, Redis, and RabbitMQ locally in an identical, reproducible way without installing three different database installers onto macOS.

### Why a Virtual Casino?
Look at `requirements.md` lines 3–5:
> **Primary Goal:** Demonstrate production-grade backend engineering, distributed systems, transactional integrity, real-time communication, event-driven architecture, security, testing, observability, and scalable system design.
> **Important Scope:** This project uses **virtual credits only**.

An online casino simulation is one of the best engineering playgrounds in existence because it forces you to solve real distributed-systems problems under strict correctness rules:
- **Zero-friction identity**: Open a page, get an anonymous account immediately (`POST /api/sessions`).
- **Financial integrity**: Two simultaneous clicks cannot spend the same 100 virtual credits twice (double-spend protection).
- **Network resilience**: If Wi-Fi drops and retries a request, the player is not charged twice (idempotency).
- **Verifiable fairness**: The player can mathematically prove the server did not rig the dice roll after seeing the bet (provable fairness).

---

## 3. Prerequisites Explained from Scratch

### A. From Plain Java `main()` to a Web Server (Embedded Tomcat)
When you run a plain Java program, the JVM executes `main()` top-to-bottom and quits.

A **web server** (specifically **Tomcat**, which Spring Boot bundles *inside* your app) changes that: inside `SpringApplication.run(...)`, Spring Boot starts an infinite event/thread loop listening on TCP port `8080`. When your browser or `curl` sends an HTTP request to `http://localhost:8080/api/sessions`, Tomcat receives the raw bytes over the network, parses the HTTP headers and body, hands it to Spring, runs your Java method, and sends back an HTTP response (usually JSON).

### B. JSON & Jackson (How Java Objects Travel Over HTTP)
Browsers and JavaScript don't understand Java `class` instances in memory. They speak **JSON** (JavaScript Object Notation)—plain text like:
```json
{ "amount": 50.0, "type": "DEPOSIT" }
```
**Jackson** is a Java library bundled automatically inside `spring-boot-starter-web`. When a JSON body arrives, Jackson inspects your Java class's fields/setters and constructs the Java object for you. When your method returns a Java object (or `Map` or `BigDecimal`), Jackson serializes it back into JSON text.

### C. Maven & `pom.xml` (Dependency Management)
If you only know plain Java, imagine needing 40 external `.jar` files (a web server, a JSON parser, a Postgres driver, a Redis client) and having to manually download each one and make sure version A doesn't crash version B.

**Maven** solves this. `pom.xml` (*Project Object Model*) is your project's recipe file. You declare *what* you need, and Maven downloads the `.jar` files from Maven Central into `~/.m2/repository`, compiles your code, runs tests, and packages your app.
- **`./mvnw`** (Maven Wrapper): A tiny script committed inside the repo so anyone can run Maven (`./mvnw spring-boot:run`) even if they haven't installed Maven globally on their machine!

### D. Spring Boot Core: IoC Container, Beans, and Annotations
In plain Java, you wire classes together manually:
```java
AccountRepository repo = new AccountRepositoryImpl();
WalletService service = new WalletService(repo);
WalletController controller = new WalletController(service);
```
In **Spring Boot**, you let Spring create and wire those objects for you:
- **Bean**: Just a normal Java object created and managed by Spring (usually one shared singleton instance per class).
- **IoC Container (Inversion of Control / `ApplicationContext`)**: Think of it as a giant `Map<Class<?>, Object>` created when the app boots. Instead of *you* calling `new WalletService(...)`, Spring holds all the instances in this container.
- **Dependency Injection (DI)**: When `WalletController` has a constructor `public WalletController(WalletService walletService)`, Spring looks inside its IoC container, finds the `WalletService` bean, and passes it in automatically!
- **Annotations** (`@SpringBootApplication`, `@RestController`, `@Service`, `@Repository`): Labels you put above classes/methods so Spring knows *what role* each class plays—e.g. `@SpringBootApplication` tells Spring: *"Start scanning this package (`com.casino.core`) and all sub-packages to find my beans, and auto-configure everything based on what's in `pom.xml`."*

### E. Docker & Docker Compose (Tiny Isolated Linux Boxes)
Installing PostgreSQL, Redis, and RabbitMQ directly on your Mac creates version conflicts and messy background services.

- **Docker Image**: A read-only template containing a pre-installed program and minimal Linux filesystem (e.g., `postgres:16`, `redis:7`, `rabbitmq:3-management`). Like a Java `class`.
- **Docker Container**: A live running instance of an image (e.g., `casino_postgres`). Like a Java `new Object()`.
- **Port Mapping (`"5432:5432"`)**: Connects port `5432` on your Mac (`localhost:5432`) to port `5432` *inside* the container.
- **Volume (`postgres_data:/var/lib/postgresql/data`)**: Containers are disposable—if you delete a container, its files vanish. A **volume** is persistent storage managed by Docker so your database tables survive `docker compose down` and restarts.
- **Docker Compose (`docker-compose.yml`)**: Starts and networks multiple containers together with one command (`docker compose up -d`).

---

## 4. Technologies & Specific Features Used

| Technology | Specific Feature Used | Why It Solves Our Problem |
|---|---|---|
| **Maven Parent POM** | `spring-boot-starter-parent` (`3.3.4`) | Locks down compatible library versions across 50+ transitive `.jar`s so we don't hit version mismatch crashes |
| **Spring Boot Starters** | `spring-boot-starter-web`, `data-jpa`, `data-redis`, `amqp`, `websocket`, `validation`, `test` | Bundles curated dependencies per capability (e.g., `web` includes Tomcat + Jackson + Spring MVC) |
| **PostgreSQL (`postgres:16`)** | Relational DB on port `5432` | Durable source of truth for accounts and financial ledger |
| **Redis (`redis:7`)** | In-memory data store on port `6379` | Fast ephemeral store for distributed sessions, caching, and idempotency keys |
| **RabbitMQ (`rabbitmq:3-management`)** | Message broker on `5672` + Admin UI on `15672` | Infrastructure prepared upfront for Milestone 4 async event workers |
| **`application.properties`** | Key-value config read by Spring at boot | Keeps DB URLs, usernames, passwords, and Redis host/port out of compiled Java code |

---

## 5. Our Plan & Code Walkthrough

### Step 1: `docker-compose.yml` (Commit `9cd9099`)
Let's read the exact `docker-compose.yml` in the repository:

```yaml
version: '3.8'

services:
  postgres:
    image: postgres:16
    container_name: casino_postgres
    environment:
      POSTGRES_USER: casino
      POSTGRES_PASSWORD: casino
      POSTGRES_DB: casinocore
    ports:
      - "5432:5432"
    volumes:
      - postgres_data:/var/lib/postgresql/data

  redis:
    image: redis:7
    container_name: casino_redis
    ports:
      - "6379:6379"
    volumes:
      - redis_data:/data

  rabbitmq:
    image: rabbitmq:3-management
    container_name: casino_rabbitmq
    ports:
      - "5672:5672"
      - "15672:15672"

volumes:
  postgres_data:
  redis_data:
```

**Line-by-line notes:**
- `postgres`: Uses official `postgres:16` image, names the container `casino_postgres`, creates user `casino`, password `casino`, and database `casinocore` on first startup, and saves database files in `postgres_data`.
- `redis`: Uses `redis:7` on standard port `6379`, persisting snapshots in `redis_data`.
- `rabbitmq`: Uses `rabbitmq:3-management`, which opens `5672` (AMQP protocol for Java) and `15672` (a browser management dashboard at `http://localhost:15672`).
- **Important factual observation:** Notice `docker-compose.yml` does **not** currently define `healthcheck:` blocks. That means `docker compose up -d` starts the containers immediately without waiting for Postgres to finish initializing its data directory—so if you start Spring Boot 0.5 seconds after `docker compose up -d`, wait a couple of seconds or verify with `docker compose ps` / `pg_isready` first.

### Step 2: `pom.xml` (Skeleton in `a9d6961` $\rightarrow$ Current State)
Key sections of our current `pom.xml`:
- **`<parent>`** (`lines 5–10`): Inherits dependency versions and plugin defaults from `spring-boot-starter-parent` version `3.3.4`.
- **Coordinates** (`lines 11–14`): `groupId = com.casino`, `artifactId = core`, `version = 0.0.1-SNAPSHOT`, `name = CasinoCore`.
- **`<properties>`** (`lines 29–33`):
  - `<java.version>17</java.version>`
  - `<lombok.version>1.18.36</lombok.version>`
  - `<skipTests>true</skipTests>` *(we'll unpack the exact JDK 27 / ByteBuddy reason in Chapters 05 & 06!)*
- **`<dependencies>`** (`lines 34–79`):
  - `spring-boot-starter-amqp` (RabbitMQ support)
  - `spring-boot-starter-data-jpa` (Hibernate + PostgreSQL ORM)
  - `spring-boot-starter-data-redis` (Redis client + `@Cacheable` backing)
  - `spring-session-data-redis` (Added in Milestone 1.2 for distributed `HttpSession`)
  - `spring-boot-starter-validation` (Jakarta validation like `@NotNull`, `@Positive`)
  - `spring-boot-starter-web` (Embedded Tomcat + Spring MVC + Jackson)
  - `spring-boot-starter-websocket` (Prepared for Milestone 3)
  - `org.postgresql:postgresql` (`<scope>runtime</scope>`—only needed when running, not compiling)
  - `org.projectlombok:lombok` (`<optional>true</optional>`)
  - `spring-boot-starter-test` (`<scope>test</scope>`)

### Step 3: `CasinoCoreApplication.java` (`src/main/java/com/casino/core/CasinoCoreApplication.java`)
```java
@SpringBootApplication
@EnableCaching
public class CasinoCoreApplication {

	public static void main(String[] args) {
		SpringApplication.run(CasinoCoreApplication.class, args);
	}

}
```
- In commit `a9d6961`, this file had only `@SpringBootApplication`. (`@EnableCaching` was added later in `b292fb5`.)
- `SpringApplication.run(...)` boots the IoC container, reads `application.properties`, connects to Postgres & Redis, scans `com.casino.core.*` for components, and starts embedded Tomcat on port `8080`.

### Step 4: `application.properties` (`src/main/resources/application.properties`)
Started in `a9d6961` with just 1 line:
```properties
spring.application.name=CasinoCore
```
*(In Chapters 02 and 03 we'll see how PostgreSQL and Redis properties were added here.)*

---

## 6. Real Hurdles We Hit & How We Solved Them

### Hurdle 1: Broken Initial `pom.xml` in `a9d6961` (Fixed in `d7f7cb6`)
Look closely at the actual `git show a9d6961 -- pom.xml` diff! When the skeleton was first committed, `pom.xml` had **invalid / incompatible Spring Boot 4-style coordinates**:
- `<version>4.1.1</version>` for `spring-boot-starter-parent`
- `spring-boot-starter-webmvc` (instead of `spring-boot-starter-web`)
- Six granular test starters (`spring-boot-starter-amqp-test`, `spring-boot-starter-data-jpa-test`, `spring-boot-starter-data-redis-test`, `spring-boot-starter-validation-test`, `spring-boot-starter-webmvc-test`, `spring-boot-starter-websocket-test`)

In Spring Boot 3.x (the stable LTS ecosystem), `spring-boot-starter-webmvc` and those split `*-test` starters don't resolve—all test utilities live inside `spring-boot-starter-test`, and the web starter is `spring-boot-starter-web`.

**The Fix (`d7f7cb6`):**
1. Changed `<parent>` version from `4.1.1` $\rightarrow$ `3.3.4`.
2. Changed `spring-boot-starter-webmvc` $\rightarrow$ `spring-boot-starter-web`.
3. Changed all `*-test` entries $\rightarrow$ `spring-boot-starter-test` *(which briefly left 6 duplicate copies until `2841151` removed the extra 5—we'll examine that in Chapter 03!)*.

### Hurdle 2: Lombok Annotation Processing Removed (`5756124`)
In `a9d6961`, `maven-compiler-plugin` had `<annotationProcessorPaths>` pointing to `lombok`. In `5756124`, that block was removed and `<lombok.version>1.18.36</lombok.version>` was added. Because newer JDKs (this machine runs OpenJDK 27!) or certain IDE setups can fail to invoke Lombok's annotation processor reliably without explicit processor paths, later commits (`7b32bc1`, `d240a97`) added manual `getId()`, constructors, and setters to `Account` and `WalletTransaction` as a rock-solid guarantee that compilation succeeds everywhere.

---

## 7. Manual Without-AI Playbook

Run these exact commands from `/Users/charancherry/dev/ccWorkSpace/Casino` to manage infrastructure and boot the app manually:

### 1. Start & Inspect Docker Infrastructure
```bash
# Start Postgres, Redis, and RabbitMQ in the background (-d = detached)
docker compose up -d

# Verify all 3 containers are running and see their port mappings
docker compose ps

# View live logs if a container keeps restarting
docker compose logs -f postgres
docker compose logs -f redis
```

### 2. Verify Infrastructure Ports Are Listening
```bash
# Check what process is listening on ports 8080, 5432, 6379
lsof -i :5432
lsof -i :6379
lsof -i :8080
```
If `lsof -i :8080` shows an old Java process already running, kill it cleanly with `kill <PID>` before starting a new instance.

### 3. Compile and Run Spring Boot via Maven Wrapper
```bash
# Compile only (fast sanity check for Java syntax errors)
./mvnw compile

# Run the application (starts Embedded Tomcat on port 8080)
./mvnw spring-boot:run
```

### 4. Read the Startup Logs Like a Pro
When `./mvnw spring-boot:run` succeeds, look for these exact milestones in the console output:
1. `Starting CasinoCoreApplication using Java ...` — JVM booted.
2. `HikariPool-1 - Start completed.` — Connection pool to PostgreSQL (`5432`) succeeded.
3. `Initialized JPA EntityManagerFactory` — Hibernate scanned `@Entity` classes and synced tables.
4. `Tomcat started on port 8080 (http)` — Web server is accepting HTTP requests.
5. `Started CasinoCoreApplication in X.XXX seconds` — Ready!

### Self-Check Exercise
1. Stop Redis with `docker compose stop redis`, start the app (`./mvnw spring-boot:run`), and observe what happens vs when Postgres is stopped (`docker compose stop postgres`). Which one causes startup to fail immediately? *(Hint: Hibernate validates/updates the SQL schema at boot, so Postgres down = boot failure!)*
2. Run `docker compose up -d` again to restore the full stack.

---

**Next Chapter:** **[02-database-entities-and-ledger-design.md](./02-database-entities-and-ledger-design.md)** — Designing safe money storage with PostgreSQL, `BigDecimal`, and JPA entities.

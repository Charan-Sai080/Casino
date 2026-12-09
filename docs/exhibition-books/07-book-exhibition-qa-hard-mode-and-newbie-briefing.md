# Book 7 — Exhibition Hard-Mode Q&A Defense & Newbie Briefing

> **Who this book is for:**
> 1. **Teammates who know nothing about the codebase yet** and need to understand the whole system in 3 minutes and deliver a smooth 60-second live demo.
> 2. **Presenters on stage** who are about to get roasted by senior engineers, professors, or judges asking *"What happens if two requests hit at the exact same millisecond?"* or *"Why didn't you just use Kafka / JWT / MongoDB?"*
> 3. **You**, reflecting on how solving real production bugs (from `iptables` rule order to 1 GB RAM OOMs) turns tutorial knowledge into real Software Engineering intuition.

---

## Section 1: The 3-Minute Newbie Briefing (For Teammates Who Know Nothing Yet)

### 1.1 The Casino Analogy: What Every Piece of CasinoCore Actually Does

Imagine walking into a real-world, high-security casino. **CasinoCore** is built the exact same way—every technology has one clear job:

| Component | Real-World Casino Role | What It Actually Is in CasinoCore |
| :--- | :--- | :--- |
| **Frontend** | **The Casino Floor** | **React 19 + Vite 6 + Tailwind CSS v4 + `shadcn/ui`**. The felt tables, 3D tumbling dice, cards, sound effects, and buttons the player sees in their browser. It never decides who wins—it only displays what the Pit Boss tells it. |
| **Nginx** | **The Security Guard & Front Door** | **Host Nginx (`:80` / `:443` HTTPS)** on our Oracle Cloud VPS (`https://cherrys-casino.work.gd`). Every visitor walks through Nginx first. It checks SSL certificates (Let's Encrypt), blocks strangers from `/api/admin/` (`403 Forbidden`), hands out the static React files, and forwards `/api/` and `/ws/` traffic to Spring Boot on `127.0.0.1:8080`. |
| **Spring Boot** | **The Pit Boss & Banker** | **Java 17 + Spring Boot 3.3.4**. The single source of truth. It validates bets, checks your balance, computes provably fair random outcomes (`SHA-256` / `HMAC-SHA256`), enforces Blackjack rules (`HIT`, `STAND`, `DOUBLE_DOWN`, `SPLIT`, `SURRENDER`), and refuses to let anyone cheat. |
| **PostgreSQL** | **The Vault** | **PostgreSQL 16 + Flyway (`V1__init.sql`, `V2__blackjack_split_columns.sql`)**. An append-only financial ledger (`wallet_transactions`) plus game rounds (`dice_bets`, `blackjack_rounds`), fairness seeds (`game_seeds`), and reliable outbox events (`outbox_events`). Money is never "edited"—every cent is an immutable `BET`, `WIN`, `DEPOSIT`, `WITHDRAWAL`, or `REFUND` row. |
| **Redis** | **The Fast Chalkboard** | **Redis 7**. Super-fast in-memory storage for things that change constantly or expire: user HTTP sessions (`Spring Session`), API rate-limit counters (`30` gameplay writes/min), cached wallet balances, and live `ZSET` leaderboards (`NET_PROFIT`, `WAGERED`). |
| **RabbitMQ** | **The Post Office** | **RabbitMQ 3**. When a game finishes, Spring Boot doesn't make the player wait for stats, leaderboards, and audit logs to update. It drops an event into the vault's outbox, and RabbitMQ's topic exchange (`casino.events.exchange`) delivers copies to 3 background workers—with automatic retries and Dead-Letter Queues (`DLQ`) if anything fails. |

> **The Golden Rule to Remember:**
> **The browser is untrusted.** Even if a hacker opens Chrome DevTools and edits the JavaScript, they cannot change a dice roll, peek at the dealer's hidden hole card (`"??"`), or spend \$100 twice—because **Spring Boot + PostgreSQL** own all math, cards, locks, and money.

---

### 1.2 How to Give a 60-Second Live Demo Without Freezing

Open **`https://cherrys-casino.work.gd`** in your browser before stepping up (your anonymous session cookie is auto-created via `POST /api/sessions` on first load, and you can top up virtual chips in **Wallet**).

Follow this exact **4-stop, 60-second script**:

1. **0:00–0:15 — Dice (`/dice`):**
   - **Click:** Adjust the target slider (e.g., `UNDER 50.00`, `1.98x` multiplier) and click **Roll Dice**.
   - **Say:** *"This is our Provably Fair Dice engine. The backend debits the bet under a PostgreSQL pessimistic row lock, computes an `HMAC-SHA256` roll from a pre-committed server seed + client seed + nonce, and animates this CSS 3D cube to the exact result."*
2. **0:15–0:35 — Blackjack (`/blackjack`):**
   - **Click:** Place a whole-number bet and click **Deal** (uses STOMP WebSockets `/app/games/blackjack/start` -> `/user/queue/blackjack`). Point at the dealer's second card (`??`), then click **Hit** or **Stand** (or **Double Down** / **Split** / **Surrender** if available).
   - **Say:** *"Blackjack runs over persistent STOMP WebSockets. Notice the dealer's hole card is masked as `??` on the server until `DEALER_TURN`—even if you inspect the network tab, the hidden card is never leaked."*
3. **0:35–0:50 — Provably Fair Verifier (`/fairness`):**
   - **Click:** Show the active `serverSeedHash`, click **Rotate Seed** (which reveals the previous `serverSeed` and generates a new pair), then click **Verify** on a past round (calls `GET /api/fairness/verify`).
   - **Say:** *"Before you ever bet, we commit to `SHA-256(serverSeed)`. Once you rotate your seed, we reveal the plaintext `serverSeed` so anyone can mathematically recompute every past dice roll or 52-card Fisher-Yates shuffle."*
4. **0:50–1:00 — Stats & Leaderboard (`/stats`):**
   - **Click:** Show `My Stats` (`GET /api/stats/me`), `Leaderboard` (`GET /api/leaderboard`), and `Audit Trail` (`GET /api/audit/events`).
   - **Say:** *"All of these stats, leaderboards, and audit logs are updated asynchronously via the Transactional Outbox pattern and RabbitMQ workers—zero dual-writes, and guaranteed at-least-once idempotent processing."*

---

## Section 2: Complete Technology Stack & Why Each One Was Chosen

Every library and infrastructure tool in `pom.xml`, `casino-frontend/package.json`, `docker-compose.yml`, and `.github/workflows/ci-cd.yml`:

### 2.1 Backend (`pom.xml`)

| Technology | Version / Artifact | Why We Chose It | Alternative We Rejected & Why |
| :--- | :--- | :--- | :--- |
| **Java** | `17` (LTS) | Long-Term Support, `record` DTOs, switch expressions, `HexFormat`, `SecureRandom`, predictable JVM memory tuning on 1 GB RAM. | **Java 8** (missing records/modern `HexFormat`) or **Java 21/25+** (Lombok/ByteBuddy friction on older plugins; see Section 5). |
| **Spring Boot** | `3.3.4` (`spring-boot-starter-parent`) | Batteries-included DI, `@Transactional`, MVC, WebSockets, AMQP, Redis, and actuator-free lean footprint. | **Node/Express** (weaker built-in `@Transactional` + JPA pessimistic locking ergonomics) or **Quarkus** (smaller ecosystem/team familiarity). |
| **Spring Web** | `spring-boot-starter-web` | Synchronous REST controllers (`22` endpoints), Servlet Filters (`CorrelationIdFilter`, `MetricsFilter`, `RateLimitFilter`), `GlobalExceptionHandler`. | **Spring WebFlux (Reactive)** — JDBC/JPA is blocking; mixing R2DBC adds massive complexity without benefit at our scale. |
| **Spring WebSocket** | `spring-boot-starter-websocket` | Native STOMP message broker (`/ws/casino`, `/app/...`, `/user/queue/...`) with session handshake auth (`SessionHandshakeInterceptor`). | **Raw WebSocket JSON** (would have to reinvent pub/sub routing, user queues, and heartbeats) or **Socket.IO** (Node-centric protocol). |
| **Spring Data JPA + Hibernate** | `spring-boot-starter-data-jpa` (`ddl-auto=validate`) | Clean repository abstractions + `@Lock(LockModeType.PESSIMISTIC_WRITE)` (`SELECT ... FOR UPDATE`) for financial safety. | **Raw JDBC** (too much boilerplate) or **`ddl-auto=update`** (dangerous in prod; silently mutates schemas). |
| **Flyway** | `flyway-core` + `flyway-database-postgresql` | Deterministic, versioned SQL migrations (`V1__init.sql`, `V2__blackjack_split_columns.sql`) verified at startup. | **Liquibase** (XML/YAML verbosity) or manual `psql` scripts (error-prone across dev/CI/prod). |
| **Spring Data Redis + Spring Session** | `spring-boot-starter-data-redis` + `spring-session-data-redis` | Externalizes HTTP sessions (`account_id`), atomic rate-limit counters (`INCR`/`EXPIRE`), balance cache, and `ZSET` leaderboards. | **In-memory `HttpSession` / `ConcurrentHashMap`** (lost on restart, breaks horizontal scaling). |
| **Spring AMQP** | `spring-boot-starter-amqp` | Declarative RabbitMQ topology (`TopicExchange`, `DirectExchange` DLX, retry interceptors, JSON converter). | **Spring `@Async`** (in-memory thread pool loses events if the JVM crashes). |
| **Spring Validation** | `spring-boot-starter-validation` | Bean Validation (`@NotNull`, `@Positive`) on request DTOs like `TransactionRequest`. | Manual `if` checks scattered across every controller. |
| **Lombok** | `1.18.36` | Eliminates getter/setter boilerplate on JPA entities (`Account`, `DiceBet`, `BlackjackRound`, `OutboxEvent`). | Hand-writing ratusan lines of boilerplate (DTOs already use Java 17 `record`s). |
| **Maven + Surefire** | `mvnw` + `maven-surefire-plugin 3.2.5` | Reproducible builds via wrapper (`./mvnw test`, `./mvnw -DskipTests package`) and JUnit 5 test execution. | **Gradle** (heavier daemon memory footprint in CI/local). |

### 2.2 Databases, Cache & Message Broker (`docker-compose.yml`)

| Technology | Image / Version | Why We Chose It | Alternative We Rejected & Why |
| :--- | :--- | :--- | :--- |
| **PostgreSQL** | `postgres:16` | Rock-solid ACID transactions, row-level `SELECT ... FOR UPDATE` locks, `NUMERIC(19,4)` exact decimal math, and `UNIQUE` constraints for idempotency. | **MongoDB** (no multi-document ACID row-locking ergonomics for financial ledgers) or **MySQL** (weaker transactional DDL/constraint features). |
| **Redis** | `redis:7` | Sub-millisecond atomic `INCR` for rate limiting, native `ZSET` (`ZINCRBY` / `ZREVRANGE`) for leaderboards, and Spring Session storage. | **Memcached** (no `ZSET` sorted sets or persistence/data structures). |
| **RabbitMQ** | `rabbitmq:3-management` | Flexible topic routing (`game.resolved.#` fan-out to 3 queues), per-message ACKs, native Dead-Letter Exchanges (`x-dead-letter-exchange`), and low RAM footprint (`192 MB` watermark). | **Apache Kafka** (requires ZooKeeper/KRaft + high RAM overhead on a 1 GB VPS; overkill for transient worker queues without multi-day replay needs). |

### 2.3 Frontend (`casino-frontend/package.json`)

| Technology | Version | Why We Chose It | Alternative We Rejected & Why |
| :--- | :--- | :--- | :--- |
| **React + React DOM** | `^19` | Component model, hooks (`useBlackjackSocket`), and ecosystem maturity. | **Vue / Svelte** (smaller ecosystem for Radix/shadcn primitives). |
| **Vite** | `^6` (`@vitejs/plugin-react`) | Sub-second HMR locally, built-in `/api` and `/ws` dev proxy, lean production static `dist/` bundle. | **Create React App** (deprecated/slow Webpack) or **Next.js** (unnecessary Node SSR server on a 1 GB RAM VPS). |
| **React Router** | `^7` | Clean client-side SPA routing across `/dice`, `/blackjack`, `/fairness`, `/stats`. | **TanStack Router** (newer/steeper setup for 4 routes). |
| **Tailwind CSS v4** | `^4` (`@tailwindcss/vite`) | Zero-runtime CSS utility engine with `@theme` design tokens (felt green, gold, win/lose accents). | **CSS Modules / Styled Components** (runtime JS overhead or slower iteration). |
| **`shadcn/ui` + Radix UI** | `shadcn ^2`, `radix-ui ^1.8.3` | Accessible, unstyled primitives (Dialogs, Sliders, Tabs) we own directly in `src/components/ui/`. | **MUI / Ant Design** (heavy bundle size and hard-to-override opinionated styling). |
| **Zustand** | `^5` | Minimal global store (`useCasinoStore.js`) for balance, session bootstrap, and mute state—callable outside React (e.g., inside `useBlackjackSocket`). | **Redux Toolkit** (boilerplate) or **React Context** (triggers unnecessary tree re-renders on balance ticks). |
| **Axios** | `^1.7` | Interceptors for automatic `401 -> POST /api/sessions` bootstrap and centralized error normalization (`extractApiError`). | **Raw `fetch`** (no built-in response interceptors or automatic JSON parsing). |
| **`@stomp/stompjs` + `sockjs-client`** | `^7` / `^1.6` | Standard STOMP 1.2 client with automatic reconnects (`reconnectDelay: 3000`) and 10s heartbeats over `wss://`. | **Raw `WebSocket`** (no STOMP frame headers like `Idempotency-Key` or `/user/queue/...` subscriptions). |
| **React Hook Form + Zod** | `^7.50` / `^3.23` | Declarative form state + schema validation (e.g., whole-number Blackjack bets, `>= 0.01` Dice bets) with `@hookform/resolvers`. | **Manual `useState` validation** (verbose and error-prone). |
| **Framer Motion** | `^12` | Smooth physics-based 3D rotations (`Dice3D.jsx`) and card/banner transitions. | **Pure CSS transitions** (harder to coordinate cumulative multi-turn 720° spins). |
| **Utility & UI Polish** | `lucide-react`, `sonner`, `next-themes`, `clsx`, `tailwind-merge`, `class-variance-authority` | Crisp SVG icons, toast notifications, theme support, and composable Tailwind variants (`cn()`). | Custom icon SVGs / hand-rolled toast queues. |
| **Web Audio API (`sound.js`)** | Browser Native | Zero-dependency sound effects + smooth BGM gain ducking + synthesized jazz-lounge fallback (`Dm9 -> G13 -> Cmaj9 -> A7alt`). | **Howler.js** (extra dependency when native `AudioContext` handles gain ducking cleanly). |

### 2.4 Infrastructure, Security & CI/CD (`.github/workflows/ci-cd.yml`)

| Technology | Role | Why We Chose It | Alternative We Rejected & Why |
| :--- | :--- | :--- | :--- |
| **Docker & Docker Compose** | Runs `postgres:16`, `redis:7`, `rabbitmq:3-management` | Isolated, reproducible backing services with named volumes (`postgres_data`, `redis_data`). | Installing 3 databases bare-metal on Ubuntu (dependency/port conflicts). |
| **Oracle Cloud `VM.Standard.E2.1.Micro`** | Free-tier Ubuntu 24.04 VPS (`129.225.127.28`, 1 OCPU, 1 GB RAM, 46.6 GB SSD) | Always-free public static IPv4 host for live exhibition access. | **Heroku / Render free tiers** (sleep after inactivity or drop WebSockets). |
| **`systemd` (`casinocore.service`)** | Runs `app.jar` (`prod` profile, `-Xms128m -Xmx300m -XX:+UseSerialGC`) | Auto-restarts on crash/reboot, logs cleanly to `journald`. | Running `nohup java -jar &` in SSH (fragile, no auto-restart). |
| **Host Nginx + Certbot** | Reverse proxy + TLS (`:443`) + static SPA host (`/var/www/casinocore`) | ~10 MB RAM, same-origin eliminates CORS/cookie issues, auto-renews Let's Encrypt certs. | **Spring Boot serving static files + TLS** (wastes precious JVM heap). |
| **GitHub Actions** | `backend-ci` (Java 17) + `frontend-ci` (Node 20) + `deploy` (`scp` + `systemctl restart`) | Offloads 1.5–2 GB RAM builds off the 1 GB VPS; blocks broken code from deploying. | Building directly on the 1 GB VPS (causes OOM freezes). |

---

## Section 3: Complete Algorithms & CS Concepts Index

### 3.1 Cryptographic Algorithms (`ProvablyFairService`, `ProvablyFairDeckService`)

1. **`SHA-256` Commitment (`ProvablyFairService.hashSeed`)**
   - Generates a 256-bit (32-byte) `serverSeed` via `java.security.SecureRandom`, hex-encoded to 64 lowercase characters.
   - Before any bet is placed, the player receives `serverSeedHash = SHA-256(serverSeed)`. Because `SHA-256` is preimage-resistant, the player cannot guess `serverSeed`, and because it is collision-resistant, the house cannot secretly swap `serverSeed` later.
2. **`HMAC-SHA256` Outcome Derivation (`ProvablyFairService.computeHmacHex`)**
   - Key = `serverSeed` (UTF-8), Message = `clientSeed + ":" + nonce` (for Dice) or `clientSeed + ":" + nonce + ":" + cursor` (for multi-draw games like Blackjack).
   - Produces a 32-byte (64-hex-char) deterministic digest, divided into `8` independent 4-byte groups (`byteGroupIndex` `0..7`).
3. **Unbiased Uniform Scaling (`ProvablyFairService.deriveUniformFloat` / `deriveUniformInt`)**
   - Reads 4 unsigned bytes `(b0, b1, b2, b3)` from the chosen 4-byte group and computes base-256 fractional scaling:
     $$\text{uniform} = \frac{b_0}{256} + \frac{b_1}{256^2} + \frac{b_2}{256^3} + \frac{b_3}{256^4} \in [0.0, 1.0)$$
   - Guards against IEEE-754 rounding to `1.0` via `Math.nextDown(1.0)`.
   - **Dice (`deriveDiceRoll`):** `floor(uniform * 10000.0)` clamped to `[0, 9999]`, scaled by 2 decimal places -> `[0.00, 99.99]`.
   - **Integer Draw (`deriveUniformInt`):** Maps `drawIndex` to `hmacCursor = drawIndex / 8` and `byteGroup = drawIndex % 8`, then `floor(uniform * maxExclusive)`.
4. **Fisher-Yates 52-Card Shuffle (`ProvablyFairDeckService.shuffleDeck`)**
   - Starts with a canonical 52-card list (`4` suits $\times$ `13` ranks).
   - Loops `i` from `51` down to `1`: draws `j = deriveUniformInt(serverSeed, clientSeed, nonce, drawIndex++, i + 1)` and swaps `deck[i]` with `deck[j]`.
   - Produces an unbiased permutation in $O(N)$ time ($51$ swaps across $7$ HMAC cursors) that is 100% reproducible during `/api/fairness/verify`.

### 3.2 Concurrency & Distributed Systems

1. **Append-Only Double-Entry / Immutable Ledger (`WalletService`, `WalletTransaction`)**
   - Balance is **never** stored as a mutable `balance` column that gets overwritten (`UPDATE accounts SET balance = balance - 10`).
   - Instead, `wallet_transactions` is an append-only ledger (`NUMERIC(19,4)`) where `BET` and `WITHDRAWAL` are negative entries and `DEPOSIT`, `WIN`, and `REFUND` are positive entries. Current balance is `SUM(amount)`. Every cent is auditable forever.
2. **Pessimistic Row Locking (`PESSIMISTIC_WRITE` / `SELECT ... FOR UPDATE`)**
   - Used in `AccountRepository.findByIdForUpdate`, `GameSeedRepository`, `BlackjackRoundRepository`, `OutboxEventRepository`, and `PlayerStatsRepository`.
   - Serializes concurrent transactions on the same player/round inside PostgreSQL so two simultaneous clicks cannot read the same balance and both succeed (preventing the classic TOCTOU double-spend race condition).
3. **Deadlock-Free Global Lock Ordering**
   - If Transaction A locks `GameSeed` then `Account`, and Transaction B locks `Account` then `GameSeed`, PostgreSQL hits a circular deadlock.
   - CasinoCore enforces a strict global lock hierarchy across `DiceGameEngine` and `BlackjackGameEngine`: **always lock `Account` first** (via `GameSettlementService.debitBet`), **then `GameSeed` / `BlackjackRound`**.
4. **`Idempotency-Key` Deduplication (`api.js`, `GameSettlementService`, `DiceGameEngine`, `BlackjackGameEngine`)**
   - Frontend generates one UUID v4 (`crypto.randomUUID()`) per user intent and sends it in the `Idempotency-Key` header.
   - Backend enforces uniqueness in PostgreSQL (`UNIQUE` constraints on `wallet_transactions.idempotency_key`, `dice_bets.idempotency_key`, etc.) and derives deterministic child keys (`baseKey + ":win"`, `baseKey + ":refund"`) so network retries never double-charge or double-credit.
5. **Transactional Outbox Pattern (`DomainEventPublisher`, `OutboxEvent`, `OutboxRelayService`)**
   - Inside the same `@Transactional` commit as the bet/round, `DomainEventPublisher` inserts a row into `outbox_events` (`status = PENDING`).
   - `OutboxRelayService` listens for `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)` to immediately publish to RabbitMQ, backed by a scheduled polling fallback (`BATCH_SIZE = 50`) with exponential backoff (`BASE_BACKOFF_MS = 1000`, `MAX_BACKOFF_MS = 60_000`, `MAX_ATTEMPTS = 5`).
6. **At-Least-Once Idempotent Consumer Deduplication (`IdempotentEventExecutor`, `ProcessedEvent`)**
   - RabbitMQ guarantees *at-least-once* delivery (duplicates can happen on network blips or restarts).
   - Every worker (`StatsWorkerService`, `LeaderboardWorkerService`, `AuditWorkerService`) wraps its work in `IdempotentEventExecutor.executeIdempotently(consumerGroup, eventId, eventType, work)`, which inserts `(consumer_group, event_id)` into `processed_events` (guarded by a `UNIQUE` constraint) in the same DB transaction as the work.
7. **Dead-Letter Queue (DLQ) (`RabbitEventConfig`, `DeadLetterRabbitListener`)**
   - Worker queues (`casino.stats.queue`, `casino.leaderboard.queue`, `casino.audit.queue`) are configured with `x-dead-letter-exchange = casino.dlx.exchange`.
   - After bounded retries fail, `RejectAndDontRequeueRecoverer` routes the poison message to `casino.*.dlq`. `DeadLetterRabbitListener` persists it into `dead_letter_events` for inspection via `GET /api/admin/dlq` or `GET /api/audit/dlq`.
8. **Redis Distributed Rate Limiting (`RedisRateLimiterService`, `RateLimitFilter`, `RateLimitTier`)**
   - Implements a **fixed-window atomic counter** in Redis (`ratelimit:<tier>:<identity>:<epochBucket>`) using `INCR` + `EXPIRE(windowSeconds + 5s grace)`.
   - Tiers: `GAMEPLAY_WRITE` (`30` req / `60s`), `ADMIN` (`60` req / `60s`), `STANDARD` (`120` req / `60s`).
   - **Fail-open design:** If Redis is unreachable, `RedisRateLimiterService` logs a warning and allows traffic so a cache outage never blocks gameplay. *(In interviews, contrast this $O(1)$ fixed-window counter with sliding-window logs/ZSETs and token-bucket burst smoothing.)*

### 3.3 Game & UI Algorithms

1. **Dice `1%` House-Edge Math (`DiceGameEngine`)**
   - Roll space: `[0.00, 99.99]` (`10,000` possible outcomes).
   - Valid `target` range: `[1.00, 98.00]`.
   - `winChance`: if `UNDER`, `winChance = target`; if `OVER`, `winChance = 99.99 - target`.
   - `multiplier = 99.00 / winChance` (rounded to 4 decimal places with `RoundingMode.HALF_EVEN`). Because `RTP_PERCENT = 99.00`, the mathematical house edge is exactly **`1.00%`**.
2. **Blackjack Ace-Softening & State Machine (`BlackjackHandEvaluator`, `BlackjackGameEngine`)**
   - **Ace-softening:** All Aces start as `11` (`acesAsEleven++`). While `total > 21 && acesAsEleven > 0`, demote one Ace by subtracting `10` (`total -= 10; acesAsEleven--`). `soft = acesAsEleven > 0`.
   - **State machine:** `CREATED` -> `BETTING` -> `DEALING` -> `PLAYER_TURN` -> `DEALER_TURN` -> `RESOLVING` -> `COMPLETED`.
   - **Actions:** `HIT`, `STAND`, `DOUBLE_DOWN` (2x bet, 1 card, auto-stand), `SPLIT` (equal-point initial pair, 2 independent hands with `activeHandIndex`), `SURRENDER` (initial 2-card hand only).
   - **Rules:** Dealer uses **S17** (hits `< 17`, stands on all `17`s including soft 17). Natural Blackjack pays **3:2** (`2.5000x` return). Standard win pays **1:1** (`2.0000x` return). House rule on `PUSH` (tie): `ZERO_PAYOUT`.
   - **Hole-card security:** `BlackjackRoundView` redacts the dealer's second card (`hidden: true`, `code: "??"`, `rank: null`, `suit: null`) until `DEALER_TURN` / `COMPLETED`.
3. **CSS 3D Transforms (`Dice3D.jsx`)**
   - Outer container sets `perspective: 700px`; inner cube sets `transformStyle: 'preserve-3d'` with 6 `<CubeFace>` divs positioned at `translateZ(56px)` along `±X`, `±Y`, `±Z`.
   - Framer Motion animates `rotateX` and `rotateY` with cumulative `rollCount * 720` degrees so the cube always tumbles forward smoothly without snapping backward.
4. **Web Audio API Gain Ducking (`sound.js`)**
   - Plays background music at `BGM_NORMAL_VOLUME = 0.30` (falling back to a Web Audio synthesized jazz-lounge chord loop `Dm9 -> G13 -> Cmaj9 -> A7alt` if `/sounds/bg-music.mp3` is absent).
   - When win/lose sound effects trigger, `duckBackgroundMusic(1500)` smoothly lowers BGM gain to `BGM_DUCKED_VOLUME = 0.06` using `gain.setTargetAtTime(..., 0.06)` and restores it after `1500ms`.

---

## Section 4: 28 Hard-Mode Exhibition Q&A Questions (Senior Engineers Roasting Us)

### A. Concurrency & Money

#### Q1. "What happens if I write a script to send 50 `POST /api/games/dice/bet` requests at the exact same millisecond with a \$10 balance?"
- **The Trap / Why They Ask It:** They're testing if you checked balance in Java memory (`if (balance >= bet)`), which fails under parallel requests (classic Time-of-Check to Time-of-Use double-spend).
- **Knockout Answer:** "Java memory never guards money. `DiceGameEngine.play()` is `@Transactional` and calls `GameSettlementService.debitBet()` -> `WalletService.processTransaction()`, which executes `accountRepository.findByIdForUpdate(accountId)` (`@Lock(LockModeType.PESSIMISTIC_WRITE)` -> `SELECT ... FOR UPDATE`). PostgreSQL serializes all 50 transactions on that `Account` row. Transaction #1 debits \$10; Transactions #2–#50 wait for the lock, then re-read `SUM(amount)` inside `wallet_transactions`, see \$0, and throw `InsufficientFundsException`."

#### Q2. "Why do you sum `wallet_transactions` instead of storing a `balance` column on `accounts`? Doesn't `SUM()` get slow?"
- **The Trap / Why They Ask It:** Testing financial ledger design vs. naive CRUD + performance awareness.
- **Knockout Answer:** "An append-only ledger (`wallet_transactions`) guarantees financial auditability—money is never silently overwritten, and every cent traces to a `roundId`, `gameType`, and `idempotencyKey`. For read performance, `WalletService.getBalance()` is annotated with `@Cacheable(value = "balances", key = "#accountId")` backed by Redis, and evicted on writes via `@CacheEvict`. Inside a locked write transaction, `SUM(amount)` runs on an indexed `account_id` column, and at scale we'd add periodic balance snapshots/checkpoints."

#### Q3. "Could two threads deadlock if one locks `Account` then `GameSeed`, and another locks `GameSeed` then `Account`?"
- **The Trap / Why They Ask It:** Testing whether you understand lock-ordering deadlocks in relational databases.
- **Knockout Answer:** "Yes—which is why CasinoCore enforces a strict **global lock ordering**: `Account` is always locked first, followed by `GameSeed` (in `DiceGameEngine`) or `BlackjackRound` / `GameSeed` (in `BlackjackGameEngine`). Because every code path acquires locks in the exact same order, a circular wait graph is mathematically impossible."

#### Q4. "What if the user's Wi-Fi drops right after clicking 'Bet', and the browser retries the request? Do they get charged twice?"
- **The Trap / Why They Ask It:** Testing idempotency end-to-end across client, network, and DB.
- **Knockout Answer:** "No. `api.js` generates a single UUID v4 via `createIdempotencyKey()` (`crypto.randomUUID()`) per user intent and sends it in the `Idempotency-Key` header. On the backend, `wallet_transactions` and game tables enforce `UNIQUE` constraints on `idempotency_key`, and `GameSettlementService` derives deterministic child keys (`baseKey + ":win"`, `baseKey + ":refund"`). A retry hits the DB constraint and cannot double-debit or double-credit."

#### Q5. "Why use `BigDecimal` with `RoundingMode.HALF_EVEN` instead of `double`?"
- **The Trap / Why They Ask It:** Classic fintech interview question on IEEE-754 floating-point drift (`0.1 + 0.2 = 0.30000000000000004`).
- **Knockout Answer:** "IEEE-754 `double` cannot represent base-10 fractions like `0.01` exactly, which causes penny leaks over thousands of bets. Every monetary amount in CasinoCore uses `BigDecimal` mapped to PostgreSQL `NUMERIC(19,4)` (4 decimal places) with `RoundingMode.HALF_EVEN` (banker's rounding) to eliminate cumulative rounding bias."

---

### B. Provably Fair & Game Logic

#### Q6. "How do I know your server isn't just picking a losing `serverSeed` after I click Roll?"
- **The Trap / Why They Ask It:** Testing if you understand the commitment scheme, not just random number generation.
- **Knockout Answer:** "Because of cryptographic commitment in `ProvablyFairService` and `SeedService`. Before you ever place a bet, the server generates a 256-bit `serverSeed` and gives you `serverSeedHash = SHA-256(serverSeed)`. You can also set your own `clientSeed` (`PUT /api/fairness/seeds/client`). When you rotate your seed (`POST /api/fairness/seeds/rotate`), we reveal the old `serverSeed`, and `/api/fairness/verify` lets you confirm `SHA-256(serverSeed) == serverSeedHash` and recompute every single `HMAC-SHA256` outcome."

#### Q7. "Why did you use base-256 fractional scaling (`b0/256 + b1/65536 + ...`) instead of `hmacInt % 10000`?"
- **The Trap / Why They Ask It:** Testing modulo bias!
- **Knockout Answer:** "`% 10000` on a 32-bit unsigned integer ($2^{32} = 4,294,967,296$) introduces **modulo bias** because $2^{32}$ is not evenly divisible by $10,000$—lower numbers would appear slightly more often. By normalizing 4 bytes into $[0.0, 1.0)$ via base-256 fractional scaling (with a `Math.nextDown(1.0)` guard) and multiplying by `maxExclusive`, every outcome has uniform probability."

#### Q8. "In Blackjack, how do you guarantee a single `HMAC-SHA256` call is enough for a 52-card shuffle?"
- **The Trap / Why They Ask It:** A single `HMAC-SHA256` is only 32 bytes = 8 four-byte draws. A 52-card Fisher-Yates shuffle needs 51 draws!
- **Knockout Answer:** "It's *not* enough—which is why `ProvablyFairService.deriveUniformInt()` uses a **cursor**! Each `HMAC-SHA256(serverSeed, clientSeed:nonce:cursor)` yields 8 draws (`byteGroup = drawIndex % 8`). As `ProvablyFairDeckService.shuffleDeck()` loops `i` from `51` down to `1`, `hmacCursor = drawIndex / 8` automatically advances across cursors `0..6` to produce 51 independent uniform draws."

#### Q9. "If a player inspects the WebSocket or REST JSON during Blackjack, can they see the dealer's face-down card?"
- **The Trap / Why They Ask It:** Checking for server-side information hiding vs. CSS-only hiding.
- **Knockout Answer:** "Never. The full deck is persisted server-side in PostgreSQL (`blackjack_rounds`), but `BlackjackRoundView` maps the dealer's hole card to `CardView(code="??", rank=null, suit=null, hidden=true)` while `state == PLAYER_TURN`. The real card is only serialized once the round transitions to `DEALER_TURN` or `COMPLETED`."

#### Q10. "What happens if a player tries to `DOUBLE_DOWN` after already hitting, or `SPLIT` with a 10 and a 9?"
- **The Trap / Why They Ask It:** Testing authoritative server-side state machine validation.
- **Knockout Answer:** "`BlackjackGameEngine` validates every action against `BlackjackState` and hand rules inside a `PESSIMISTIC_WRITE` lock on `BlackjackRound`. `DOUBLE_DOWN` and `SURRENDER` throw `IllegalStateException` unless the hand has exactly 2 cards; `SPLIT` uses `BlackjackHandEvaluator.canSplit()` to verify equal Blackjack point values on an initial pair (e.g., `K` and `Q` are both `10`, `10` and `9` are rejected)."

---

### C. WebSockets & Real-Time

#### Q11. "How do you authenticate WebSocket connections if browsers don't let you set custom `Authorization` headers on `new WebSocket(...)`?"
- **The Trap / Why They Ask It:** Many devs fail here or put JWTs in URL query strings (which leak into Nginx/proxy logs).
- **Knockout Answer:** "We use **HTTP-only session cookies** (`SPRING_SESSION` / `JSESSIONID`) shared over the same origin (`https://cherrys-casino.work.gd`). During the initial HTTP `Upgrade` handshake, `SessionHandshakeInterceptor` reads the authenticated `account_id` from the Redis-backed HTTP session, and `AccountPrincipalHandshakeHandler` binds it as the STOMP `Principal`—so `/user/queue/blackjack` and `/user/queue/errors` are strictly scoped to that player."

#### Q12. "What happens if a player's WebSocket drops mid-Blackjack hand?"
- **The Trap / Why They Ask It:** Testing real-time reconnect recovery.
- **Knockout Answer:** "`useBlackjackSocket.js` configures `@stomp/stompjs` with `reconnectDelay: 3000` and `10000ms` heartbeats. As soon as `onConnect` fires on reconnect, the hook automatically calls `getActiveBlackjackRound()` (`GET /api/games/blackjack/rounds/active`) and `refreshBalance()` via REST, restoring the exact authoritative table state without losing the hand."

#### Q13. "Why use STOMP over WebSocket instead of plain REST polling or Server-Sent Events (SSE)?"
- **The Trap / Why They Ask It:** Testing protocol trade-offs.
- **Knockout Answer:** "REST polling wastes bandwidth and adds latency; SSE is unidirectional (server-to-client only). Blackjack is bidirectional and multi-turn—STOMP over WebSocket gives us persistent full-duplex framing, `/app/...` command routing, `/user/queue/...` private per-player channels, and built-in heartbeats."

#### Q14. "Your `package.json` has `sockjs-client`, yet `useBlackjackSocket.js` connects to `wss://.../ws/casino`. Why?"
- **The Trap / Why They Ask It:** Checking if you actually know what your own code does in production!
- **Knockout Answer:** "We initially considered SockJS fallback, but modern browsers and our Nginx reverse proxy (configured with `Upgrade`, `Connection "upgrade"`, and `proxy_read_timeout 86400s`) support native RFC 6455 `wss://` directly. `WebSocketConfig` registers `/ws/casino` cleanly without SockJS's extra HTTP polling/iframe overhead, and `@stomp/stompjs` v7 speaks native WebSocket directly."

---

### D. Distributed Events & Reliability

#### Q15. "Why didn't you just call `rabbitTemplate.convertAndSend(...)` directly inside `DiceGameEngine.play()`?"
- **The Trap / Why They Ask It:** The **Dual-Write Problem**!
- **Knockout Answer:** "That's a classic dual-write bug. If PostgreSQL commits the bet and then RabbitMQ is temporarily down (or the JVM crashes 1ms later), the money moved but the stats/audit event is lost forever. Conversely, if you publish to RabbitMQ *before* DB commit and Postgres rolls back, workers record a phantom win. By writing to `outbox_events` in the **same PostgreSQL transaction**, both commit or roll back atomically."

#### Q16. "If `OutboxRelayService` polls the database, doesn't that add latency? And if it uses `@TransactionalEventListener(AFTER_COMMIT)`, what if RabbitMQ is down at that exact millisecond?"
- **The Trap / Why They Ask It:** Testing hybrid push + pull outbox architecture.
- **Knockout Answer:** "We get the best of both worlds: `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)` triggers `relayById()` immediately for sub-second latency in the happy path. If RabbitMQ is down, the `outbox_events` row stays `PENDING`, and the scheduled `relayPendingEvents()` poller retries it with exponential backoff (`1s` base up to `60s`, max `5` attempts) under `SELECT ... FOR UPDATE`."

#### Q17. "What if RabbitMQ delivers the same `GameResolvedEvent` twice to `StatsWorkerService`? Won't `totalBets` and `netProfit` be double-counted?"
- **The Trap / Why They Ask It:** At-least-once delivery vs. exactly-once processing.
- **Knockout Answer:** "No, because every consumer uses `IdempotentEventExecutor.executeIdempotently(consumerGroup, eventId, eventType, work)`. It inserts `(consumer_group, event_id)` into `processed_events` (which has a DB `UNIQUE` constraint) inside the **same transaction** as updating `player_stats` or `audit_logs`. A duplicate message either short-circuits on `existsByConsumerGroupAndEventId` or hits `DataIntegrityViolationException` and is safely ignored."

#### Q18. "Why does `LeaderboardWorkerService` catch Redis exceptions and continue instead of throwing to the DLQ?"
- **The Trap / Why They Ask It:** Graceful degradation vs. strict consistency.
- **Knockout Answer:** "PostgreSQL (`player_stats`, `audit_logs`) is our source of truth. If Redis is temporarily unavailable, we log a warning and continue in degraded mode so a Redis blip doesn't poison-pill the leaderboard queue or block `processed_events`."

#### Q19. "What happens to a message that keeps failing in RabbitMQ (e.g., malformed JSON or a bug in a worker)?"
- **The Trap / Why They Ask It:** Infinite requeue loops ("poison pill" messages) can peg CPU at 100%.
- **Knockout Answer:** "`RabbitEventConfig` configures bounded exponential-backoff retries followed by `RejectAndDontRequeueRecoverer`. RabbitMQ routes the rejected message via `casino.dlx.exchange` to the corresponding Dead-Letter Queue (`casino.stats.dlq`, `casino.leaderboard.dlq`, or `casino.audit.dlq`), where `DeadLetterRabbitListener` saves it to `dead_letter_events` for admin inspection (`GET /api/admin/dlq`)."

---

### E. Frontend & Browser Security

#### Q20. "How does a new user get an account without a login screen? Isn't that insecure?"
- **The Trap / Why They Ask It:** Testing session bootstrap and CSRF/cookie hardening.
- **Knockout Answer:** "On first API `401`, Axios's response interceptor automatically calls `POST /api/sessions`, which creates an anonymous `Account` and sets an `HttpOnly`, `SameSite=Lax`, `Secure=true` session cookie (in `prod` via `application-prod.properties`). Because Nginx serves both the React UI and `/api/` from the same origin (`https://cherrys-casino.work.gd`), `HttpOnly` prevents XSS from stealing the session ID, and `SameSite=Lax` mitigates CSRF."

#### Q21. "Why put Zod validation on the frontend if the backend already validates everything?"
- **The Trap / Why They Ask It:** Client-side vs. server-side validation responsibilities.
- **Knockout Answer:** "Frontend Zod + React Hook Form validation is for **UX** (instant feedback, preventing invalid whole-number Blackjack bets or negative numbers from hitting the network). Backend validation (`@NotNull`, `@Positive`, and engine checks) is for **security**, because anyone can bypass the browser with `curl`."

#### Q22. "If you run `curl https://cherrys-casino.work.gd/api/admin/overview` with the right `X-Admin-Key`, why does it return `403`?"
- **The Trap / Why They Ask It:** Testing defense-in-depth at the reverse proxy layer.
- **Knockout Answer:** "Nginx explicitly blocks `/api/admin/` with `return 403;` from the public internet. Even though `AdminDashboardController` also validates `X-Admin-Key` using constant-time `MessageDigest.isEqual` (to prevent timing attacks), exposing admin endpoints on the public internet is unnecessary risk—we only access them via SSH tunnel or `127.0.0.1:8080`."

#### Q23. "If a user opens your app on `https://cherrys-casino.work.gd/dice` and hits Browser Refresh (`F5`), how does Nginx know to serve React instead of 404?"
- **The Trap / Why They Ask It:** Classic SPA routing question (and a real bug we hit!).
- **Knockout Answer:** "Nginx uses `try_files $uri /index.html;` so unknown paths fall back to React's `index.html` and React Router renders `/dice`. Crucially, we **removed `$uri/`** from `try_files`, because `/var/www/casinocore/dice/` is a real directory holding `dice-1.png`..`dice-6.png`—with `$uri/`, Nginx tried to list that directory on `/dice` reload and returned `403 Forbidden`."

---

### F. Linux, Docker, HTTPS & CI/CD

#### Q24. "How are you running PostgreSQL, Redis, RabbitMQ, Spring Boot, and Nginx on a 1 GB RAM Oracle Free Tier VM without crashing?"
- **The Trap / Why They Ask It:** Default JVM + 3 databases easily consume 2+ GB RAM and trigger Linux OOM Killer.
- **Knockout Answer:** "Four-part tuning: (1) A **4 GB SSD swapfile** with `vm.swappiness=10`; (2) **Offloading builds**—GitHub Actions compiles Maven and Vite on 7+ GB runners, while the VPS only runs `app.jar` and static `dist/`; (3) **Hard memory caps**—JVM uses `-Xms128m -Xmx300m -XX:+UseSerialGC` (no multi-thread G1GC overhead on 1 vCPU), Redis `maxmemory 64mb`, Postgres `shared_buffers=128MB`, RabbitMQ `vm_memory_high_watermark.absolute=192MB`; (4) **Host Nginx** serves static files in ~10 MB RAM."

#### Q25. "Why did `curl` to port `80`/`443` fail with `Connection refused` even after opening ports in Oracle Cloud's VCN Security List?"
- **The Trap / Why They Ask It:** Cloud firewall vs. OS-level `iptables` firewall.
- **Knockout Answer:** "Oracle Ubuntu images ship with a default `iptables` `INPUT` rule `REJECT all -- reject-with icmp-host-prohibited` at line 5. `iptables` evaluates top-to-bottom and stops at the first match, so appending `ACCEPT` rules at lines 6–7 never executed. We deleted the bottom rules, inserted ports `80` and `443` at line 5 **above** `REJECT`, and saved them with `netfilter-persistent save`."

#### Q26. "How does `https://cherrys-casino.work.gd` get HTTPS, and why does Spring Boot need `server.forward-headers-strategy=framework`?"
- **The Trap / Why They Ask It:** TLS termination at Nginx vs. backend cookie `Secure` flag.
- **Knockout Answer:** "Let's Encrypt Certbot (`certbot --nginx`) terminates TLS at Nginx on `:443` and proxies plain HTTP to `127.0.0.1:8080`. Without `X-Forwarded-Proto $scheme` in Nginx and `server.forward-headers-strategy=framework` in `application-prod.properties`, Spring Boot would think the request was plain HTTP and refuse to mark `Secure` session cookies properly."

#### Q27. "Why does your CI/CD pipeline have `needs: [backend-ci, frontend-ci]` before `deploy`?"
- **The Trap / Why They Ask It:** Testing CI/CD safety gates.
- **Knockout Answer:** "In `.github/workflows/ci-cd.yml`, `deploy` only runs on `push` to `main` *after* both `./mvnw test` + `./mvnw -DskipTests package` and `npm ci && npm run build` pass. If any JUnit test or Vite build fails, deployment is blocked automatically so `https://cherrys-casino.work.gd` never goes down."

#### Q28. "Why is `spring.jpa.hibernate.ddl-auto=validate` and `spring.flyway.baseline-on-migrate=false` in `application-prod.properties`?"
- **The Trap / Why They Ask It:** Preventing accidental production schema corruption.
- **Knockout Answer:** "Flyway owns all schema changes (`V1__init.sql`, `V2__blackjack_split_columns.sql`). Setting Hibernate to `validate` ensures the app refuses to boot if JPA entities don't match the database, rather than silently altering production tables."

---

## Section 5: "What I Learned & Challenges I Faced" (Newbie-to-SWE Journey)

Building CasinoCore from an empty folder to a live HTTPS production app taught us lessons no tutorial ever mentions:

1. **JDK 17 vs. Newer Host JDKs (Lombok & ByteBuddy):**
   - *What broke:* Running Maven tests locally on newer host JDKs caused ByteBuddy/Mockito dynamic agent warnings and Lombok annotation-processor compatibility issues.
   - *What we learned:* Pin `<java.version>17</java.version>` and `<lombok.version>1.18.36</lombok.version>` in `pom.xml`, configure `maven-surefire-plugin` with `-XX:+IgnoreUnrecognizedVMOptions -XX:+EnableDynamicAgentLoading -Xshare:off -Dnet.bytebuddy.experimental=true`, and use Temurin 17 in GitHub Actions so local, CI, and prod match.
2. **Ubuntu `iptables` Rule Order:**
   - *What broke:* Opening ports `80` and `443` in Oracle Cloud VCN wasn't enough—connections were still refused in 15ms.
   - *What we learned:* Cloud security lists are only the outer gate. Inside the VM, `iptables` is **order-sensitive**; an `ACCEPT` rule below a `REJECT` rule is dead code.
3. **Nginx `try_files` `/dice` `403 Forbidden`:**
   - *What broke:* Navigating to `/dice` worked via React Router, but hitting Refresh (`F5`) returned `403 Forbidden`.
   - *What we learned:* `try_files $uri $uri/ /index.html;` checks `$uri/` as a directory—and because `/var/www/casinocore/dice/` existed for `dice-1.png`..`dice-6.png`, Nginx tried to serve the directory instead of `index.html`. Removing `$uri/` fixed it immediately.
4. **WebSocket vs. SockJS in Production:**
   - *What broke:* Mixing SockJS fallback paths with strict reverse proxies adds unnecessary handshake/iframe complexity.
   - *What we learned:* With Nginx configured for `Upgrade` + `Connection "upgrade"` + `proxy_read_timeout 86400s`, native `wss://` via `@stomp/stompjs` v7 is simpler, faster, and pairs cleanly with REST state recovery (`GET /api/games/blackjack/rounds/active`) on reconnect.
5. **React `key` Remounting & Animation Continuity:**
   - *What broke:* Changing a component's `key` on every state tick unmounts and remounts the DOM node, killing CSS 3D transitions and Framer Motion interpolation.
   - *What we learned:* Keep keys stable (`dealer-${idx}-${card.code}`) and track cumulative rotation (`rollCount * 720` + `prevSpinRef` in `Dice3D.jsx`) so animations stay buttery-smooth.
6. **Surviving on 1 GB RAM (`VM.Standard.E2.1.Micro`):**
   - *What broke:* Compiling Java/Vite on a 1 GB VM spikes to 1.5–2 GB RAM and triggers the Linux OOM Killer.
   - *What we learned:* Separate **build** (GitHub Actions) from **runtime** (VPS), add 4 GB SSD swap (`vm.swappiness=10`), and cap every runtime process (`-Xmx300m -XX:+UseSerialGC`, Redis `64mb`, Postgres `128MB`, RabbitMQ `192MB`).
7. **Avoiding Dual-Writes:**
   - *What broke (by design):* Early mental models wanted to just call `rabbitTemplate.convertAndSend()` after saving a bet—which silently loses events if RabbitMQ blips.
   - *What we learned:* State and events must share one ACID transaction (**Transactional Outbox**), and consumers must assume duplicates (**IdempotentEventExecutor** + `processed_events`). That single mental shift is the bridge from "student project" to "production distributed system."

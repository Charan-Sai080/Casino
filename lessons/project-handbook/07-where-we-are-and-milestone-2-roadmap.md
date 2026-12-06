# Chapter 07: Where We Are & Milestone 2–5 Roadmap

## 1. Where We Are in the Journey

You have now walked through every single commit, file, bug, and architecture choice from an empty folder (`9cd9099`) to `HEAD` (`668a617`).

**Current Project Snapshot** (from `progress/progress.md`, `progress/task-board.md`, `milestones/milestone-2-plan.md`, and `.claude/state/milestone-2-plan.md`):
- **Milestone 1 (Core Foundation & Identity)**: **100% Complete, Hardened, and Officially Locked** (`668a617`).
  - Task 1: Core Entities & JPA Repositories (`Account`, `WalletTransaction`)
  - Task 2: Anonymous Distributed Sessions (`SessionController`, `SessionService`, Spring Session + Redis)
  - Task 3: Wallet Ledger & Pessimistic Locking (`WalletController`, `WalletService`, `SELECT ... FOR UPDATE`)
  - Task 4: Caching & Resilient Idempotency (`@Cacheable`/`@CacheEvict`, Redis Degraded Mode)
  - Task 5: Codebase Hardening (Atomic `SET NX EX`, `@ControllerAdvice`, AOP bypass fix, 1-min vs 24-hr idempotency fix, `BET`/`WITHDRAWAL` negation)
- **Milestone 2 (Provably Fair Game Engine — Dice)**:
  - **2.0 Planner**: **Complete** (`milestones/milestone-2-plan.md` & `.claude/state/milestone-2-plan.md` written)
  - **Next Immediate Step**: **2.0 Architect** (DB Schema, Cryptographic Flow & API Contracts) $\rightarrow$ **2.0 Task Manager** $\rightarrow$ **2.1–2.4 Implementer** $\rightarrow$ **2.5 Reviewer**.

---

## 2. The Problem & The Goal (Milestone 2: Provably Fair Dice)

### Plain-English Analogy
Suppose a carnival worker flips a coin behind a curtain and yells *"Heads, you lose!"* Why would any player trust them? How do you know they didn't look at your \$500 bet and decide *"Actually, let's make it lose"*?

Now suppose **before** you place your bet, the carnival worker writes their secret random number (`serverSeed`) inside a sealed tamper-proof envelope and hands you a **cryptographic fingerprint** of that envelope (`SHA-256(serverSeed)`). You also add **your own random word** (`clientSeed`) and a round counter (`nonce`). After you're done playing, they open the envelope and reveal `serverSeed`. You can check two things yourself:
1. Does `SHA-256(revealedServerSeed)` match the fingerprint they gave you *before* you bet? (Proves they couldn't swap the seed!)
2. Does `HMAC-SHA256(serverSeed, clientSeed + ":" + nonce)` produce the exact dice roll you saw? (Proves the outcome was 100% deterministic math!)

That is **Commit-Reveal Provable Fairness**—and it is how industry platforms (like Stake and Roobet, as noted in `milestones/milestone-2-plan.md`) mathematically prove games aren't rigged.

---

## 3. Prerequisites Explained from Scratch (Java Cryptography)

### A. `java.util.Random` vs `java.security.SecureRandom`
- `new Random()`: Uses a predictable mathematical formula (`Linear Congruential Generator`) seeded from the system clock. If an attacker observes a few outputs, they can predict future dice rolls!
- **`java.security.SecureRandom`**: Reads true hardware/OS entropy (`/dev/urandom`). Cryptographically unpredictable—mandatory for `serverSeed` generation.

### B. SHA-256 Commitment (`MessageDigest`)
A **cryptographic hash function** (like `SHA-256` via `MessageDigest.getInstance("SHA-256")`) takes any string and turns it into a fixed 64-character hex fingerprint:
- **One-way**: Given `serverSeedHash`, nobody can reverse-engineer `serverSeed`.
- **Collision-resistant**: The server cannot find a *different* `serverSeed` that produces the same `serverSeedHash`.

### C. HMAC-SHA256 (`javax.crypto.Mac`)
**HMAC-SHA256** (*Hash-based Message Authentication Code*) combines a secret key (`serverSeed`) and a message (`clientSeed + ":" + nonce`) into a deterministic 32-byte (256-bit) digest:
```text
HMAC-SHA256(key = serverSeed, message = clientSeed + ":" + nonce)
```
Neither the server alone nor the player alone can pick the roll:
- The server committed `serverSeed` *before* seeing your `clientSeed` or bet.
- You chose `clientSeed`, and every bet increments `nonce` (`1, 2, 3...`), so the same seed pair produces a fresh, deterministic roll every round.

### D. Turning Bytes Into a Dice Roll `[0.00, 99.99]`
Per `milestones/milestone-2-plan.md`:
1. Take the **first 4 bytes** of the HMAC-SHA256 digest.
2. Convert them into an unsigned 32-bit integer (`0` to `4,294,967,295`—in Java, use `long` with `& 0xFFFFFFFFL` because Java `int` is signed!).
3. Map uniformly onto `[0.00, 99.99]` (10,000 discrete outcomes `0..9999` divided by `100.0`).

---

## 4. Technologies & Specific Features Planned for Milestone 2

| Milestone 2 Component | Planned Java / Spring Feature | Purpose |
|---|---|---|
| **Cryptographic Core** | `SecureRandom`, `MessageDigest` (`SHA-256`), `Mac` (`HmacSHA256`) | Generates 64-char hex seeds, commitment hashes, and deterministic `[0.00, 99.99]` rolls |
| **Precision Game Math** | `BigDecimal`, `RoundingMode.HALF_EVEN` | Exact multiplier (`99.0 / winChance`) & payout calculation with 1.00% House Edge (99.0% RTP) |
| **Seed Lifecycle** | `GameSeed` entity (`ACTIVE` / `REVEALED`), `SeedService` | Never leaks active `serverSeed`; reveals plaintext `serverSeed` only when rotated |
| **Audit Trail** | `DiceBet` entity + `dice_bets` table | Records `betAmount`, `target`, `condition`, `winChance`, `multiplier`, `rollResult`, `payout`, `won`, `serverSeedHash`, `clientSeed`, `nonce` |
| **Atomic Settlement** | `@Transactional` calling `WalletService.processTransaction` | Deducts bet (`"BET"`) and credits payout (`"WIN"`, key `idempotencyKey + "-win"`) atomically |
| **Public Verification** | `FairnessController` (`GET /api/games/verify`) | Stateless endpoint where anyone inputs `(serverSeed, clientSeed, nonce)` and verifies the roll |

---

## 5. How Milestone 2 Plugs Straight Into Milestone 1

Look at how every piece we built in Chapters 01–05 clicks together for a single Dice bet (`milestones/milestone-2-plan.md` lines 28–36):

```text
Client: POST /api/games/dice/bet
  (Cookie: SESSION=...  |  Idempotency-Key: k-99  |  { target: 50.00, condition: "UNDER", betAmount: 100.00 })
        │
        ▼
[1] Spring Session + Redis resolves SESSION cookie ──▶ account_id
        │
        ▼
[2] @Transactional DiceService.playDice(accountId, request, idempotencyKey)
        │
        ├──▶ Validate: 1.00 <= target <= 98.00, betAmount > 0
        ├──▶ Calculate: winChance, multiplier = 99.0 / winChance (HALF_EVEN)
        │
        ├──▶ Call Milestone 1 WalletService.processTransaction(accountId, betAmount, "BET", idempotencyKey)
        │       ├── Acquires PostgreSQL SELECT ... FOR UPDATE on accounts row
        │       ├── Negates betAmount (-100.00) & verifies currentBalance >= 100.00
        │       └── Saves -100.00 BET row & @CacheEvict("balances")
        │
        ├──▶ Increment nonce on active GameSeed (NEVER exposing unrevealed serverSeed!)
        ├──▶ Compute roll = ProvablyFairService.roll(serverSeed, clientSeed, nonce)
        │
        ├──▶ If won:
        │       Call WalletService.processTransaction(accountId, payout, "WIN", idempotencyKey + "-win")
        │
        └──▶ Save DiceBet audit record & return DiceBetResponse
```

**Notice the power of `@Transactional` propagation!**
Because `DiceService.playDice` is `@Transactional` and calls `WalletService.processTransaction` (which is a *separate* Spring bean, so the Spring AOP proxy **IS** invoked properly!), Spring's default `Propagation.REQUIRED` joins all of them into **one single PostgreSQL transaction**. If saving `DiceBet` fails at step 5, PostgreSQL rolls back **both** the `"WIN"` credit and the `"BET"` debit automatically!

### Milestone 2 Endpoints Planned (`milestones/milestone-2-plan.md`)
- `POST /api/games/dice/bet` — Play a dice round
- `GET /api/games/dice/seed` — Inspect active `serverSeedHash` (NOT `serverSeed`!), `clientSeed`, and `nonce`
- `POST /api/games/dice/seed/rotate` — Mark current seed `REVEALED`, return plaintext `serverSeed` for verification, generate fresh active seed
- `GET /api/games/verify` — Public stateless fairness verification endpoint

---

## 6. Bird's-Eye Map of Milestones 3, 4 & 5

*(Based on `milestones/milestones.md` and `progress/progress.md`—note how `progress/progress.md` orders M3–M5 slightly differently from `milestones/milestones.md` while covering the exact same four pillars:)*

| Pillar | What We Will Build | Technologies Already Prepared in `pom.xml` / `docker-compose.yml` |
|---|---|---|
| **Real-Time WebSockets & Multiplayer** | Persistent WebSocket connections, room/table membership, heartbeats, reconnect state sync, server-authoritative table pushes | `spring-boot-starter-websocket` (already in `pom.xml`!) |
| **Complex Multi-Step Games** | `GameEngine` interface + multi-state machines (`CREATED` $\rightarrow$ `BETTING` $\rightarrow$ `DEALING` $\rightarrow$ `PLAYER_TURN` $\rightarrow$ `DEALER_TURN` $\rightarrow$ `RESOLVING` $\rightarrow$ `COMPLETED`) for **Blackjack** and **Roulette** | Builds on Milestone 1 Ledger + Milestone 2 `ProvablyFairService` |
| **Distributed Event Pipeline** | Domain events (`GameResolved`), RabbitMQ exchanges/queues, async background workers (Stats, Leaderboards, Audit Logs), exponential backoff retries + Dead Letter Queues (DLQ) | `spring-boot-starter-amqp` + `rabbitmq:3-management` (already running in `docker-compose.yml` on `5672`/`15672`!) |
| **Observability & Cloud Production** | Redis rate limiting, structured JSON logs with `X-Request-ID`, Prometheus metrics & Grafana dashboards, `/health` & `/ready` probes, Admin Dashboard, final concurrency & load tests | Spring Boot Actuator / Micrometer + Redis |

---

## 7. Manual Without-AI Playbook: How to Start Milestone 2 Yourself

1. **Review the existing Milestone 2 spec** before writing code:
   Read `milestones/milestone-2-plan.md` line by line and verify each formula:
   - Roll Under `target = 49.50`: `winChance = 49.50`, `multiplier = 99.0 / 49.50 = 2.00`.
   - Roll Over `target = 50.50`: `winChance = 100.00 - 50.50 = 49.50`, `multiplier = 99.0 / 49.50 = 2.00`.
2. **Test your understanding of `BigDecimal` & Java `Mac` in a scratch JUnit test** before building any controller:
   - Generate 32 random bytes with `SecureRandom` $\rightarrow$ hex string (64 chars).
   - Hash with `MessageDigest.getInstance("SHA-256")`.
   - Compute `Mac.getInstance("HmacSHA256")` for `clientSeed + ":" + nonce`.
   - Extract bytes `0..3` as an unsigned 32-bit `long`, map to `0..9999`, divide by `100.00`.
   - Assert that calling the function 10 times with the exact same inputs returns the **exact same `BigDecimal`** every time.
3. **Follow the 6-step feature recipe from Chapter 06** (`Entity` $\rightarrow$ `Repository` $\rightarrow$ `Service` $\rightarrow$ `DTO` $\rightarrow$ `Controller` $\rightarrow$ `Tests`), checking for:
   - No `@Data` on JPA `@Entity` classes (Chapter 02).
   - No AOP self-invocation inside `@Service` (Chapter 05).
   - Never exposing `serverSeed` while `status == ACTIVE` (Chapter 07 / `risks.md`).

**Congratulations—you now understand every line, design pattern, and battle-tested fix in CasinoCore from Level 0 to Today!**

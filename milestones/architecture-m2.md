# Milestone 2: Architecture & Reusable Game Framework (Provably Fair + Dice)

## 1. Architectural Vision: Reusable Core, Pluggable Games
Per the project requirements (`requirements.md` §14, §17–§20) and Milestone 2 goals, Milestone 2 must **not** hardcode cryptography, seed management, or settlement logic inside the Dice game. Instead, we separate **Shared Reusable Infrastructure** from **Game-Specific Rules**:

```text
┌─────────────────────────────────────────────────────────────────────────┐
│                         HTTP / REST Layer                               │
│  DiceController (/api/games/dice/*)   FairnessController (/api/fairness/*) │
└───────────────┬───────────────────────────────────┬─────────────────────┘
                │                                   │
                ▼                                   ▼
┌───────────────────────────────┐     ┌───────────────────────────────────┐
│   Game-Specific Engine        │     │  Reusable Fairness & Seed Layer   │
│   DiceGameEngine              │────▶│  - ProvablyFairService (CSPRNG,   │
│   (implements GameEngine)     │     │    SHA-256, HMAC-SHA256, Cursors) │
│   - Target/Condition Rules    │     │  - SeedService (Commit-Reveal,    │
│   - House Edge (1%) & Payout  │     │    Atomic Nonce Increment)        │
└───────────────┬───────────────┘     └───────────────────────────────────┘
                │
                ▼
┌─────────────────────────────────────────────────────────────────────────┐
│                 Reusable Settlement & Ledger Layer                      │
│  GameSettlementService ──▶ WalletService (Pessimistic Lock + Redis)     │
│  (Atomic @Transactional: Debit BET -> Increment Nonce -> Credit WIN)    │
└─────────────────────────────────────────────────────────────────────────┘
```

### Package & Module Map (`com.casino.core`)
- **`com.casino.core.fairness`** *(100% Game-Agnostic & Reusable)*
  - `ProvablyFairService`: Pure, stateless cryptographic primitives (seed generation, SHA-256 commitment, HMAC-SHA256 derivation, cursor-based uniform floats, Dice/Int/Shuffle extractors).
  - `SeedService`: Manages `GameSeed` lifecycle (`ACTIVE` vs `REVEALED`), pessimistic nonce locking, client seed updates, and seed rotation.
  - `FairnessController`: Public & session-scoped endpoints for seed inspection, seed rotation, client seed updates, and stateless roll verification across any `GameType`.
- **`com.casino.core.game`** *(Shared Game Abstractions)*
  - `GameType` enum: `DICE`, `BLACKJACK`, `ROULETTE`, `BACCARAT`.
  - `GameEngine<REQ, RES>` interface: Explicit contract for single-step / round-capable engines (`getGameType()`, `play(...)`), keeping future games (`RouletteEngine`, `BaccaratEngine`) uniform without premature over-abstraction.
  - `GameSettlementService`: Reusable transactional wrapper coordinating `WalletService` `BET` debits and `WIN` payouts with deterministic idempotency keys and `roundId`/`gameType` tagging.
- **`com.casino.core.game.dice`** *(First Pluggable Game)*
  - `DiceCondition` enum: `UNDER`, `OVER`.
  - `DiceGameEngine` (implements `GameEngine<DiceBetRequest, DiceBetResponse>`): Pure Dice rules, win chance, multiplier math, and `DiceBet` persistence.
  - `DiceController`: `POST /api/games/dice/bet`, `GET /api/games/dice/history`.

---

## 2. Reusable Cryptographic Specification (`ProvablyFairService`)

### Why Pure JDK Cryptography (No Extra Dependencies)
Instead of adding third-party hash wrappers, we use standard JDK 17 primitives (`java.security.SecureRandom`, `java.security.MessageDigest`, `javax.crypto.Mac` with `HmacSHA256`, and `java.util.HexFormat`). Zero external dependencies, thread-safe instantiation per call for `MessageDigest`/`Mac`, and shared singleton `SecureRandom`.

### Algorithms
1. **Server Seed Generation (`generateServerSeed()`)**:
   - Generate `32` random bytes via `SecureRandom` (256 bits of CSPRNG entropy).
   - Encode as 64-character lowercase hex string (`HexFormat.of().formatHex(bytes)`).
2. **Commitment Hash (`hashSeed(serverSeed)`)**:
   - Compute `SHA-256` of UTF-8 `serverSeed` bytes; encode as 64-character lowercase hex.
3. **HMAC Digest Derivation (`computeHmacHex`)**:
   - Single-output standard format (used by Dice, Crash, Roulette):
     $$\text{HMAC} = \text{HMAC-SHA256}(\text{key} = \text{serverSeed}, \text{msg} = \text{clientSeed} + \text{":"} + \text{nonce})$$
   - Multi-output cursor format (reusable for Blackjack/Baccarat deck shuffles):
     $$\text{HMAC}_{\text{cursor}} = \text{HMAC-SHA256}(\text{key} = \text{serverSeed}, \text{msg} = \text{clientSeed} + \text{":"} + \text{nonce} + \text{":"} + \text{cursor})$$
4. **Uniform Float Conversion (`deriveUniformFloat`, Stake-Standard 4-Byte Scaling)**:
   - Take 4 consecutive unsigned bytes $[b_0, b_1, b_2, b_3]$ from the HMAC digest:
     $$r = \frac{b_0}{256^1} + \frac{b_1}{256^2} + \frac{b_2}{256^3} + \frac{b_3}{256^4} \in [0, 1)$$
   - **Why 4-byte base-256 scaling instead of `% 10000`?** Simple integer modulo introduces modulo bias ($2^{32} \bmod 10000 \neq 0$). Base-256 fractional scaling produces uniform distribution over $[0, 1)$ and scales cleanly to any game:
     - **Dice (`deriveDiceRoll`)**: $\lfloor r \times 10000 \rfloor / 100.00 \in [0.00, 99.99]$ (`BigDecimal`, scale `2`).
     - **Roulette (`deriveUniformInt(bound = 37)`)**: $\lfloor r \times 37 \rfloor \in \{0..36\}$.
     - **Blackjack / Baccarat (`deriveFloats(count)`)**: Uses `cursor` + 8 byte-groups per HMAC to drive Fisher-Yates shuffles.

---

## 3. Database Design (PostgreSQL)

### A. Table: `game_seeds` *(Reusable Across All Games)*
Stores commit-reveal state per user account.

| Column | Type | Constraints / Notes |
| :--- | :--- | :--- |
| `id` | `UUID` | Primary Key |
| `account_id` | `UUID` | FK $\rightarrow$ `accounts(id)`, `NOT NULL` |
| `server_seed` | `VARCHAR(64)` | `NOT NULL` — **NEVER exposed via DTO while `status = 'ACTIVE'`** |
| `server_seed_hash` | `VARCHAR(64)` | `NOT NULL` — SHA-256 commitment shown before bets |
| `client_seed` | `VARCHAR(64)` | `NOT NULL` — Player-customizable (default generated CSPRNG hex if omitted) |
| `nonce` | `BIGINT` | `NOT NULL`, default `0` — Increments atomically per bet |
| `status` | `VARCHAR(16)` | `NOT NULL` (`ACTIVE` or `REVEALED`) |
| `created_at` | `TIMESTAMPTZ` | `NOT NULL` |
| `revealed_at` | `TIMESTAMPTZ` | `NULL` until rotated |

**Critical Indexes & Concurrency Constraints:**
- **One Active Seed Invariant:** Partial unique index:
  `CREATE UNIQUE INDEX uq_game_seeds_active_account ON game_seeds (account_id) WHERE status = 'ACTIVE';`
  *(Note: Since Hibernate `ddl-auto=update` does not always create partial unique indexes natively, we will also enforce row-level locking via `findActiveByAccountIdForUpdate` using `@Lock(LockModeType.PESSIMISTIC_WRITE)` and guard rotation/creation transactionally, plus document/include an optional SQL migration script or `@PostConstruct`/Flyway note.)*
- Index on `(account_id, created_at DESC)` for seed audit history.

### B. Table: `dice_bets` *(Dice Round Audit Log)*
Stores immutable snapshots of every Dice round for history and verification.

| Column | Type | Constraints / Notes |
| :--- | :--- | :--- |
| `id` | `UUID` | Primary Key (also used as `round_id` in `wallet_transactions`) |
| `account_id` | `UUID` | FK $\rightarrow$ `accounts(id)`, `NOT NULL` |
| `seed_id` | `UUID` | FK $\rightarrow$ `game_seeds(id)`, `NOT NULL` |
| `bet_amount` | `NUMERIC(19,4)` | `NOT NULL`, `> 0` |
| `target` | `NUMERIC(5,2)` | `NOT NULL` (`1.00` to `98.00`) |
| `condition` | `VARCHAR(10)` | `NOT NULL` (`UNDER` or `OVER`) |
| `win_chance` | `NUMERIC(5,2)` | `NOT NULL` |
| `multiplier` | `NUMERIC(10,4)` | `NOT NULL` |
| `roll_result` | `NUMERIC(5,2)` | `NOT NULL` (`0.00` to `99.99`) |
| `payout` | `NUMERIC(19,4)` | `NOT NULL` (`0.0000` on loss) |
| `won` | `BOOLEAN` | `NOT NULL` |
| `server_seed_hash` | `VARCHAR(64)` | `NOT NULL` (snapshot for fast display) |
| `client_seed` | `VARCHAR(64)` | `NOT NULL` (snapshot at roll time) |
| `nonce` | `BIGINT` | `NOT NULL` (snapshot at roll time) |
| `idempotency_key` | `VARCHAR(128)` | `UNIQUE` (nullable only if omitted; required on bet endpoint) |
| `created_at` | `TIMESTAMPTZ` | `NOT NULL` |

**Indexes:**
- `idx_dice_bets_account_created` on `(account_id, created_at DESC)` for player bet history.
- `uq_dice_bets_seed_nonce` on `(seed_id, nonce)` — **Defense-in-depth guarantee that a `(seed_id, nonce)` pair can NEVER be used twice!**

### C. Evolution to `wallet_transactions` *(Backwards-Compatible Extension)*
Add two optional nullable columns to `WalletTransaction` (matching `requirements.md` §10):
- `game_type` (`VARCHAR(32)`, nullable)
- `round_id` (`UUID`, nullable)
Keep the existing 4-arg `WalletService.processTransaction(accountId, amount, type, idempotencyKey)` delegating to an overloaded 6-arg version so Milestone 1 controllers and tests continue working untouched.

---

## 4. Dice Mathematical Rules (`DiceGameEngine`)

- **Roll Space:** `0.00` to `99.99` ($10,000$ discrete outcomes, $0.01$ step).
- **Target Bounds:** `1.00 <= target <= 98.00` (scale `2`).
- **Win Condition & Win Chance:**
  - `UNDER`: wins if `rollResult < target` $\rightarrow$ $\text{winChance} = \text{target}$ (since outcomes `0.00` through `target - 0.01` total `target * 100` out of `10000` outcomes = `target%`).
  - `OVER`: wins if `rollResult > target` $\rightarrow$ $\text{winChance} = 99.99 - \text{target}$? Wait — let's be exact!
    If outcomes are $\{0.00, 0.01, \dots, 99.99\}$ ($10,000$ values):
    - `rollResult < target`: count is $\text{target} \times 100$, so probability is $\frac{\text{target}}{100} \implies \text{winChance} = \text{target}\%$.
    - `rollResult > target`: count of values strictly greater than `target` (up to `99.99`) is $(99.99 - \text{target}) \times 100$. E.g., for `target = 50.00`, `rollResult >= 50.01` has $4,999$ outcomes ($49.99\%$), whereas `rollResult >= target` has $50.00\%$.
    - **Industry Convention (Stake/Primedice):** Either `OVER` means `roll > target` with `winChance = 99.99 - target` (and `target` in `[1.00, 98.99]`), OR `OVER` means `roll >= (100.00 - winChance)` where `roll > target` uses `winChance = 99.99 - target` (using `99.99 - target` ensures exact fairness between `winChance` and `multiplier` with zero hidden house edge!). Let's explicitly define:
      - `UNDER`: wins when `rollResult < target`, `winChance = target` (`[1.00, 98.00]`).
      - `OVER`: wins when `rollResult > target`, `winChance = 99.99 - target` (`[1.00, 98.00]`, giving `winChance` in `[1.99, 98.99]`).
      - **Important:** Using exact `winChance` in the multiplier formula guarantees true `1.00%` house edge (`99.0%` RTP) in both `UNDER` and `OVER` modes!
- **House Edge & Multiplier:**
  - `HOUSE_EDGE = 1.00%` $\rightarrow$ `RTP = 99.00`.
  - $\text{multiplier} = \frac{99.00}{\text{winChance}}$ rounded `HALF_EVEN` to scale `4`.
- **Payout:**
  - Win: `betAmount.multiply(multiplier).setScale(2, RoundingMode.HALF_EVEN)` (or scale `4` matching ledger `NUMERIC(19,4)`). Let's use scale `4` for ledger precision consistency (`BigDecimal` scale `4`, `RoundingMode.HALF_EVEN`).
  - Loss: `0.0000`.

---

## 5. Concurrency, Lock Ordering & Transactional Flow

### Deadlock Prevention (Strict Lock Ordering)
Every bet touches two locked rows: `accounts` (via `WalletService`) and `game_seeds` (via `SeedService`).
To **prevent database deadlocks**, all code paths MUST acquire row locks in one strict global order:
1. **First:** Lock `accounts` row (`AccountRepository.findByIdForUpdate`)
2. **Second:** Lock active `game_seeds` row (`GameSeedRepository.findActiveByAccountIdForUpdate`)

### Atomic Bet Execution Sequence (`@Transactional`)
1. **Idempotency Pre-Check (Controller / Service):**
   - Require `Idempotency-Key` header on `POST /api/games/dice/bet` (prevent accidental double-bets on retry).
   - Check Redis `idempotency:dice:{accountId}:{key}` $\rightarrow$ acquire atomic `lock:dice:{accountId}:{key}` via `SETNX` (with Redis degraded-mode fallback backed by `uq_dice_bets` / `wallet_transactions.idempotency_key` DB unique constraints).
2. **Debit Bet:** `GameSettlementService` locks `Account`, checks balance, records `-betAmount` (`BET`, `gameType = DICE`, `roundId = roundId`).
3. **Consume Nonce & Compute Roll:** `SeedService` locks active `GameSeed` (creating one if none exists yet), reads `currentNonce = seed.getNonce()`, increments `seed.setNonce(currentNonce + 1)`, and saves `GameSeed`. Computes `rollResult` via `ProvablyFairService.deriveDiceRoll(serverSeed, clientSeed, currentNonce)`.
4. **Evaluate & Credit Win (if `won == true`):** `GameSettlementService` records `+payout` (`WIN`, `idempotencyKey = key + ":win"`, `gameType = DICE`, `roundId = roundId`).
5. **Persist Audit Record:** Save `DiceBet` with snapshots (`serverSeedHash`, `clientSeed`, `nonce`).
6. **Commit:** If ANY step throws (e.g., `InsufficientFundsException`), the entire transaction rolls back — neither wallet balance nor seed nonce is mutated!

---

## 6. REST API Contracts

### A. Reusable Fairness & Seed Endpoints (`FairnessController` — `/api/fairness`)

#### 1. Get Current Active Seed Commitment
- `GET /api/fairness/seeds/active` (Requires session `account_id`)
- **Response `200 OK`:**
  ```json
  {
    "seedId": "uuid",
    "serverSeedHash": "64-char-sha256-hex",
    "clientSeed": "player-client-seed",
    "nonce": 12,
    "status": "ACTIVE",
    "serverSeed": null
  }
  ```
  *(Note: Auto-provisions an initial active seed if the account doesn't have one yet. `serverSeed` is ALWAYS `null` while `ACTIVE`.)*

#### 2. Rotate Server Seed (Commit-Reveal)
- `POST /api/fairness/seeds/rotate` (Requires session `account_id`)
- **Optional Body:** `{ "nextClientSeed": "optional-custom-seed" }`
- **Behavior:** Marks current `ACTIVE` seed as `REVEALED` (sets `revealedAt`), creates a new `ACTIVE` seed pair, and returns BOTH the newly revealed old seed (for auditing past bets) and the new active commitment.
- **Response `200 OK`:**
  ```json
  {
    "revealedSeed": {
      "seedId": "old-uuid",
      "serverSeed": "revealed-64-char-plaintext-hex",
      "serverSeedHash": "old-hash",
      "clientSeed": "old-client-seed",
      "totalBets": 12,
      "status": "REVEALED",
      "revealedAt": "2026-12-06T16:00:00Z"
    },
    "activeSeed": {
      "seedId": "new-uuid",
      "serverSeed": null,
      "serverSeedHash": "new-hash",
      "clientSeed": "new-or-carried-client-seed",
      "nonce": 0,
      "status": "ACTIVE"
    }
  }
  ```

#### 3. Update Client Seed
- `PUT /api/fairness/seeds/client` (Requires session `account_id`)
- **Body:** `{ "clientSeed": "my-lucky-seed-2026" }` (`@NotBlank`, `@Size(min = 1, max = 64)`)
- **Behavior:** Rotates the server seed safely or updates `clientSeed` on a fresh seed?
  - **Crucial Fairness Rule:** If `nonce > 0` on the current `ACTIVE` seed, changing `clientSeed` in-place keeps the same `serverSeed`, which is safe mathematically because `nonce` keeps incrementing (`HMAC(S, newC:nonce)`). However, storing a `client_seed` snapshot on every `DiceBet` row ensures historical verification remains 100% accurate even after `clientSeed` changes!

#### 4. Public Stateless Verification (`GET /api/fairness/verify`)
- **Query Params:** `gameType` (default `DICE`), `serverSeed`, `clientSeed`, `nonce` (`>= 0`)
- **Response `200 OK`:**
  ```json
  {
    "gameType": "DICE",
    "serverSeedHash": "computed-sha256-of-serverSeed",
    "hmacHex": "computed-hmac-sha256",
    "rollResult": 42.73
  }
  ```

---

### B. Dice Gameplay Endpoints (`DiceController` — `/api/games/dice`)

#### 1. Play a Dice Bet
- `POST /api/games/dice/bet` (Requires session `account_id` + `Idempotency-Key` header)
- **Request Body (`DiceBetRequest`):**
  ```json
  {
    "betAmount": 50.00,
    "target": 50.00,
    "condition": "UNDER"
  }
  ```
  - Validations: `@NotNull @Positive betAmount`, `@NotNull @DecimalMin("1.00") @DecimalMax("98.00") target`, `@NotNull condition`.
- **Response `200 OK` (`DiceBetResponse`):**
  ```json
  {
    "betId": "uuid",
    "betAmount": 50.0000,
    "target": 50.00,
    "condition": "UNDER",
    "winChance": 50.00,
    "multiplier": 1.9800,
    "rollResult": 23.41,
    "won": true,
    "payout": 99.0000,
    "newBalance": 10049.0000,
    "serverSeedHash": "64-char-hex",
    "clientSeed": "player-seed",
    "nonce": 0,
    "createdAt": "2026-12-06T16:01:00Z"
  }
  ```
- **Errors:** `400 Bad Request` (validation / `InsufficientFundsException`), `401 Unauthorized` (missing session), `409 Conflict` (concurrent duplicate `Idempotency-Key`).

#### 2. Get Dice Bet History
- `GET /api/games/dice/history?page=0&size=20` (Requires session `account_id`)
- Returns paginated list of `DiceBetResponse` (excluding `newBalance` or using `DiceHistoryItem`).

---

## 7. Known M1 Technical Debt & Pre-M2 Fixes Identified
1. **Tests Disabled in Maven:** `pom.xml` currently contains `<skipTests>true</skipTests>` due to Mockito/ByteBuddy JDK agent flags. We should fix/enable test execution (e.g., verify active JDK version and remove `<skipTests>true</skipTests>`) so Milestone 2 unit and integration tests actually run in `mvn test`.
2. **Missing Balance Endpoint & Starter Credits:** `WalletController` lacks `GET /api/wallet/balance`, and `SessionService.createSessionAccount()` creates an empty `0.00` account instead of granting initial virtual credits (`INITIAL_GRANT`, e.g., `10000.00` as described in `architecture-m1.md`). Adding both makes the game playable out of the box.
3. **Scoped Idempotency Keys in Redis:** `WalletController` currently uses `"idempotency:" + idempotencyKey` globally across accounts; scoping Redis keys by `accountId` (e.g., `"idempotency:dice:" + accountId + ":" + key`) avoids cross-user collisions.

---

## 8. Decision Log & Tradeoffs
- **Decision:** Separate `/api/fairness/*` (`SeedService`, `ProvablyFairService`) from `/api/games/dice/*` (`DiceGameEngine`).
  - **Tradeoff:** Slightly more classes upfront vs. `DiceController` owning seeds directly, but eliminates refactoring when adding Roulette (M3/M4) and Blackjack (M3).
- **Decision:** Pessimistic locking on `game_seeds` (`SELECT ... FOR UPDATE`) for `nonce` increments instead of Redis `INCR`.
  - **Tradeoff:** Slightly higher DB lock duration per bet vs. Redis `INCR`, **but** keeps `nonce` strictly transactional with PostgreSQL wallet debits/credits — if a bet fails `InsufficientFundsException`, the nonce automatically rolls back instead of drifting out of sync!
- **Decision:** Keep `GameEngine<REQ, RES>` lightweight for synchronous games now, without forcing multi-turn state-machine methods (`hit`, `stand`) until Blackjack in Milestone 3 (`StatefulGameEngine` can extend or sit alongside it).

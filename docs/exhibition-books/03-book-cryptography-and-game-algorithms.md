# Book 3: Cryptography & Game Algorithms — From `Math.random()` to Provably Fair Engines

> **Series:** CasinoCore Exhibition Engineering Books  
> **Scope:** Cryptographic Randomness, Commit-Reveal Protocols, Unbiased Scaling, Fisher-Yates Deck Shuffling, `GameSettlementService`, Dice `1%` House Edge Math, and the Blackjack State Machine.

---

## Chapter 1: Why `Math.random()` Is a Security & Trust Liability

If you ask a junior developer to build a virtual dice roll or a card shuffler, their first instinct is almost always:

```java
// NEVER do this in a real-money or competitive game
int roll = (int) (Math.random() * 100);
```

At first glance, `Math.random()` (which delegates to `java.util.Random`) looks random enough. In reality, it fails on **two** catastrophic fronts:

### 1. Predictability (LCG State Reconstruction)
`java.util.Random` is a **Linear Congruential Generator (LCG)** with a 48-bit internal state:

$$S_{n+1} = (S_n \times 25214903917 + 11) \bmod 2^{48}$$

Each call to `nextInt()` returns only the upper 32 bits of $S_{n+1}$. Because the state space is tiny ($2^{48}$), an attacker who observes just **two** consecutive outputs can brute-force the remaining 16 bits in milliseconds, reconstruct $S_n$, and predict **every future card, dice roll, and roulette spin**.

### 2. The Trust Deficit (Blind Trust)
Even if you replace `java.util.Random` with `java.security.SecureRandom` (a **CSPRNG** backed by the OS kernel entropy pool `/dev/urandom` / `getrandom()`), you have only solved *external* predictability. You have **not** solved *player trust*.

How does the player know the server didn't peek at their \$1,000 bet on `UNDER 50.00` and secretly force the roll to `73.42`?

### The Locked-Box Analogy
Imagine playing a coin-flip game with a dealer over the phone:
- **Blind Trust:** You call *"Heads!"* The dealer flips a coin in their room and says *"Sorry, Tails."* You have zero proof.
- **Provably Fair (Commit-Reveal):**
  1. Before you bet, the dealer rolls a die inside a locked titanium box, takes a photo, seals it with a cryptographic wax seal (`SHA-256(serverSeed)`), and sends you the **wax seal hash**.
  2. You contribute your own entropy (`clientSeed`) and the bet counter (`nonce`) increments.
  3. The outcome is computed deterministically by combining both secrets via `HMAC-SHA256(serverSeed, clientSeed + ":" + nonce)`.
  4. When you rotate your seed, the dealer opens the box and reveals the plaintext `serverSeed`. You verify that `SHA-256(serverSeed)` equals the wax seal you received *before* you ever placed a bet, and re-run the HMAC formula yourself.

Neither the house nor the player can cheat.

---

## Chapter 2: The Cryptographic Core (`ProvablyFairService` & `SeedService`)

In CasinoCore, the stateless cryptographic primitives live in [`ProvablyFairService.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/fairness/ProvablyFairService.java), built exclusively on JDK 17 standard library primitives (`SecureRandom`, `MessageDigest`, `Mac`, `HexFormat`).

### 2.1 Server Seed Generation & SHA-256 Pre-Commitment
`ProvablyFairService` generates a 256-bit (32-byte) server seed using a static `SecureRandom` instance and encodes it as a 64-character lowercase hex string:

```java
private static final int SERVER_SEED_BYTE_LENGTH = 32;

public String generateServerSeed() {
    byte[] bytes = new byte[SERVER_SEED_BYTE_LENGTH];
    SECURE_RANDOM.nextBytes(bytes);
    return HEX_FORMAT.formatHex(bytes);
}
```

Before the player ever sees a round, `hashSeed(String seed)` computes the **SHA-256 commitment digest**:

$$H = \text{SHA-256}(\text{serverSeed})$$

Because SHA-256 is pre-image resistant ($2^{256}$ operations to invert), publishing `serverSeedHash` locks the casino into `serverSeed` without leaking it.

### 2.2 Keyed Entropy Mixing: `HMAC-SHA256`
Every bet combines three inputs:
- **Key:** `serverSeed` (secret until rotation)
- **Message:** `clientSeed + ":" + nonce` (or `clientSeed + ":" + nonce + ":" + cursor` for multi-draw games)

```java
public String computeHmacHex(String serverSeed, String clientSeed, long nonce) {
    return computeHmacHex(serverSeed, clientSeed + ":" + nonce);
}

public String computeHmacHex(String serverSeed, String clientSeed, long nonce, int cursor) {
    return computeHmacHex(serverSeed, clientSeed + ":" + nonce + ":" + cursor);
}
```

Why use an incremental `nonce` (`0, 1, 2, ...`) instead of rotating `serverSeed` on every bet? Because SHA-256 exhibits the **avalanche effect**: changing `nonce` from `0` to `1` produces a completely uncorrelated 256-bit digest. One committed `serverSeed` can power thousands of bets while keeping verification ergonomic.

### 2.3 Unbiased Uniform Byte Scaling
A 64-character hex HMAC digest represents **32 bytes** (256 bits). `ProvablyFairService` divides those 32 bytes into **8 groups of 4 bytes** (`BYTE_GROUPS_PER_HMAC = 8`, `BYTES_PER_FLOAT = 4`).

Naive implementations often do `integer % maxExclusive`, which introduces **modulo bias** whenever $2^{32}$ is not evenly divisible by `maxExclusive`. Instead, `deriveUniformFloat(String hmacHex, int byteGroupIndex)` performs **base-256 fractional scaling**:

$$U = \frac{b_0}{256} + \frac{b_1}{256^2} + \frac{b_2}{256^3} + \frac{b_3}{256^4} \in [0.0, 1.0)$$

```java
int b0 = Byte.toUnsignedInt(hmacBytes[offset]);
int b1 = Byte.toUnsignedInt(hmacBytes[offset + 1]);
int b2 = Byte.toUnsignedInt(hmacBytes[offset + 2]);
int b3 = Byte.toUnsignedInt(hmacBytes[offset + 3]);

double uniform = b0 / 256.0
        + b1 / 65536.0
        + b2 / 16777216.0
        + b3 / 4294967296.0;

// Guard against any hypothetical IEEE-754 rounding pushing the upper bound to 1.0.
return uniform >= 1.0 ? Math.nextDown(1.0) : uniform;
```

Notice `Byte.toUnsignedInt(...)`! Java's `byte` is signed (`-128` to `127`). Failing to convert to unsigned `[0, 255]` would produce negative fractions and completely corrupt the distribution.

For multi-draw games (like a 52-card shuffle), `deriveUniformInt(serverSeed, clientSeed, nonce, drawIndex, maxExclusive)` maps `drawIndex` across 8-group HMAC cursors:
- `hmacCursor = drawIndex / 8`
- `byteGroup = drawIndex % 8`
- `scaled = (long) Math.floor(uniform * (double) maxExclusive)`

### 2.4 Seed Lifecycle & Lock Ordering (`SeedService` & `GameSeed`)
[`GameSeed.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/fairness/GameSeed.java) persists `serverSeed`, `serverSeedHash`, `clientSeed`, `nonce` (starting at `0L`), `status` (`ACTIVE` or `REVEALED`), `createdAt`, and `revealedAt`.

[`SeedService.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/fairness/SeedService.java) enforces a **strict global lock ordering** to prevent PostgreSQL deadlocks:
1. **Lock `Account` first** (`accountRepository.findByIdForUpdate(accountId)`)
2. **Lock `GameSeed` second** (`gameSeedRepository.findActiveByAccountIdForUpdate(accountId)`)

In `consumeNextNonce(accountId)`, it atomically reads `usedNonce = activeSeed.getNonce()`, increments `activeSeed.setNonce(usedNonce + 1L)`, and returns a `SeedConsumption` record inside the same ACID transaction as the bet.

In `rotateSeed(accountId, nextClientSeed)`:
1. Marks the current `ACTIVE` seed as `REVEALED` with `revealedAt = Instant.now()` and flushes it.
2. Generates a fresh `ACTIVE` seed (with `nonce = 0L`) and returns both the revealed seed (now safe to expose plaintext `serverSeed`) and the new active seed (`serverSeedHash` only).

[`FairnessController.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/fairness/FairnessController.java) exposes:
- `GET /api/fairness/seeds/active`
- `POST /api/fairness/seeds/rotate`
- `PUT /api/fairness/seeds/client`
- `GET /api/fairness/verify?gameType=DICE|BLACKJACK&serverSeed=...&clientSeed=...&nonce=...` — a **public, stateless** endpoint that recomputes `serverSeedHash`, `hmacHex`, and either `deriveDiceRoll(hmacHex)` or `provablyFairDeckService.shuffleDeckCodes(serverSeed, clientSeed, nonce)`.

---

## Chapter 3: Fisher-Yates 52-Card Shuffle (`ProvablyFairDeckService`)

A naive shuffle like `Collections.shuffle(deck)` uses `java.util.Random` and cannot be reproduced from a seed. Sorting by random keys (`sort((a, b) -> random())`) is biased and $O(N \log N)$.

[`ProvablyFairDeckService.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/game/card/ProvablyFairDeckService.java) implements the **$O(N)$ unbiased Fisher-Yates shuffle** over a canonical 52-card deck:

```java
public List<Card> shuffleDeck(String serverSeed, String clientSeed, long nonce) {
    List<Card> deck = new ArrayList<>(CANONICAL_DECK);
    int drawIndex = 0;
    for (int i = deck.size() - 1; i >= 1; i--) {
        int j = provablyFairService.deriveUniformInt(serverSeed, clientSeed, nonce, drawIndex++, i + 1);
        Collections.swap(deck, i, j);
    }
    return List.copyOf(deck);
}
```

### How Many HMACs Does One Shuffle Use?
The loop runs for `i = 51` down to `1` — that is **51 draws** (`drawIndex` `0` through `50`).
Since each `HMAC-SHA256` provides **8** 4-byte groups (`BYTE_GROUPS_PER_HMAC = 8`):
- `drawIndex = 0..7` uses `cursor = 0`
- `drawIndex = 8..15` uses `cursor = 1`
- ...
- `drawIndex = 48..50` uses `cursor = 6`

Every single one of the $52!$ permutations is deterministically reproducible by any client or auditor given `(serverSeed, clientSeed, nonce)`.

### Redacted Card Views (`CardView`)
[`CardView.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/game/card/CardView.java) enforces at the type level that hidden cards (such as the dealer's hole card during `PLAYER_TURN`) **never** leak `rank` or `suit`:

```java
public static final String HIDDEN_CODE = "??";

public static CardView hiddenCard() {
    return new CardView(HIDDEN_CODE, null, null, true);
}
```

Its compact constructor validates that if `hidden == true`, `code` must be `"??"` and both `rank` and `suit` must be `null`.

---

## Chapter 4: Separation of Concerns (`GameEngine` & `GameSettlementService`)

Why shouldn't `DiceGameEngine` or `BlackjackGameEngine` directly manipulate `Account.balance` or create `WalletTransaction` rows?

Because wallet accounting (pessimistic locking, double-entry ledger invariants, idempotency keys, insufficient-funds checks) is **shared financial infrastructure**. Mixing it into every game engine would duplicate critical financial code and invite bugs.

1. [`GameEngine.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/game/GameEngine.java) defines the common contract for single-step game engines:
   ```java
   public interface GameEngine<REQ, RES> {
       GameType getGameType();
       RES play(UUID accountId, REQ request, String idempotencyKey);
   }
   ```
   Supported verticals in [`GameType.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/game/GameType.java): `DICE`, `BLACKJACK`, `ROULETTE`, `BACCARAT`.

2. [`GameSettlementService.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/game/GameSettlementService.java) is the transactional facade over `WalletService` with three operations:
   - `debitBet(accountId, betAmount, gameType, roundId, idempotencyKey)` -> records `"BET"` with key `normalizedKey`
   - `creditWin(accountId, payout, gameType, roundId, baseIdempotencyKey)` -> records `"WIN"` with key `baseIdempotencyKey + ":win"`
   - `refundPush(accountId, amount, gameType, roundId, baseIdempotencyKey)` -> records `"REFUND"` with key `baseIdempotencyKey + ":refund"`

Notice the suffix convention (`:win`, `:refund`): a single round's HTTP `Idempotency-Key` can safely drive both the debit and the credit without colliding in the wallet's unique idempotency index!

---

## Chapter 5: Dice `1%` House Edge Mathematics (`DiceGameEngine`)

[`DiceGameEngine.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/game/dice/DiceGameEngine.java) implements provably fair Dice with a **99.00% RTP (1.00% House Edge)**.

### 5.1 Roll Space & Derivation
`ProvablyFairService.deriveDiceRoll(hmacHex)` takes `byteGroupIndex = 0` and maps $U \in [0.0, 1.0)$ into `[0.00, 99.99]` (10,000 discrete outcomes):

```java
int scaled = (int) Math.floor(uniform * 10000.0);
int clamped = Math.min(9999, Math.max(0, scaled));
return BigDecimal.valueOf(clamped, 2); // scale 2 -> 0.00 to 99.99
```

### 5.2 `UNDER` vs `OVER` & Strict Boundary Loss
Players choose a `target` in `[1.00, 98.00]` (scale 2) and a `condition` (`UNDER` or `OVER`).

Look closely at `computeWinChance` and `isWin`:

```java
private static final BigDecimal MAX_ROLL_SPACE = new BigDecimal("99.99");
private static final BigDecimal RTP_PERCENT = new BigDecimal("99.00");

private static BigDecimal computeWinChance(BigDecimal target, DiceCondition condition) {
    return switch (condition) {
        case UNDER -> target;
        case OVER -> MAX_ROLL_SPACE.subtract(target);
    };
}

private static boolean isWin(BigDecimal rollResult, BigDecimal target, DiceCondition condition) {
    return switch (condition) {
        case UNDER -> rollResult.compareTo(target) < 0;
        case OVER -> rollResult.compareTo(target) > 0;
    };
}
```

- **Strict inequality (`<` and `>`):** Landing **exactly** on `target` (`rollResult == target`) is a **loss** in both modes!
  - If `condition == UNDER` and `target == 50.00`: winning rolls are `0.00` through `49.99` (5,000 of 10,000 outcomes = `50.00%`).
  - If `condition == OVER` and `target == 50.00`: winning rolls are `50.01` through `99.99` (4,999 of 10,000 outcomes = `49.99%`, matching `99.99 - 50.00 = 49.99`).
- **Multiplier & Payout:**
  $$\text{multiplier} = \frac{99.00}{\text{winChance}} \quad (\text{scale 4, } \texttt{HALF\_EVEN})$$
  $$\text{payout} = \text{betAmount} \times \text{multiplier} \quad (\text{scale 4, } \texttt{HALF\_EVEN})$$

Because $\text{winChance} \times \text{multiplier} = 99.00\%$, the expected return on every valid target is **0.99** (1.00% house edge).

### 5.3 Execution Order Inside `DiceGameEngine.play`
1. Validate `betAmount` (scale 4) and `target` (`1.00..98.00`, scale 2).
2. Compute `winChance` and `multiplier`.
3. **Lock Order 1 (`Account`):** `gameSettlementService.debitBet(...)`.
4. **Lock Order 2 (`GameSeed`):** `seedService.consumeNextNonce(accountId)`.
5. Derive `rollResult`, evaluate `isWin`, and if won, call `gameSettlementService.creditWin(...)`.
6. Persist `DiceBet` (`saveAndFlush`), call `domainEventPublisher.recordGameResolved(...)` (transactional outbox), and update `casinoMetricsRegistry.recordBet(...)`.

In [`DiceController.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/game/dice/DiceController.java), `POST /api/games/dice/bet` wraps `play(...)` with Redis idempotency caching (`idempotency:dice:{accountId}:{key}`, 24h TTL) and a distributed concurrency lock (`lock:dice:{accountId}:{key}`, `SET NX`, 1m TTL returning `409 Conflict` if in-flight), degrading gracefully if Redis is unavailable.

---

## Chapter 6: The Blackjack State Machine (`BlackjackGameEngine`)

Unlike Dice (single-step), Blackjack is a **multi-step persisted state machine** ([`BlackjackRound.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/game/blackjack/BlackjackRound.java) + [`BlackjackGameEngine.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/game/blackjack/BlackjackGameEngine.java)).

### 6.1 Hand Scoring & Ace `11 -> 1` Softening (`BlackjackHandEvaluator`)
[`BlackjackHandEvaluator.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/game/blackjack/BlackjackHandEvaluator.java) evaluates hands without mutating card objects:
1. Sum all cards, initially counting every `ACE` as `11` and tracking `acesAsEleven`.
2. Face cards (`TEN`, `JACK`, `QUEEN`, `KING`) count as `10`.
3. While `total > 21 && acesAsEleven > 0`, demote one Ace from `11` to `1` (`total -= 10; acesAsEleven--`).
4. If `acesAsEleven > 0` after demotion, the hand is **soft** (`isSoft == true`).
5. `isBlackjack(cards)` requires `cards.size() == 2 && calculateScore(cards) == 21` (a 21 after a split or hit is *not* a natural Blackjack).
6. `canSplit(cards)` allows splitting any 2-card hand with equal Blackjack point values (`cardPointValue(0) == cardPointValue(1)`, e.g., `K` + `10`).

### 6.2 Starting a Round (`startRound`)
1. **Lock Order 1 (`Account`):** `gameSettlementService.debitBet(...)`.
2. Ensure no active round exists (`existsByAccountIdAndState(accountId, PLAYER_TURN)`).
3. **Lock Order 2 (`GameSeed`):** `seedService.consumeNextNonce(accountId)`.
4. Shuffle the 52-card deck via `provablyFairDeckService.shuffleDeck(...)`.
5. Deal alternating cards:
   - `playerCards = [deck[0], deck[2]]`
   - `dealerCards = [deck[1], deck[3]]`
   - `nextDrawIndex = 4`
6. Check naturals immediately:
   - Both natural: `COMPLETED`, `PUSH`, `payout = 0.0000` (**Push = Loss house rule** — the bet is not refunded).
   - Player natural only: `COMPLETED`, `PLAYER_BLACKJACK`, `payout = bet * 2.5000` (**3:2 payout**).
   - Dealer natural only: `COMPLETED`, `DEALER_WIN`, `payout = 0.0000`.
   - Neither natural: `PLAYER_TURN` (hole card masked in [`BlackjackRoundView.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/game/blackjack/dto/BlackjackRoundView.java)).

> **Security invariant:** `BlackjackRound` stores the full `deckCards` in PostgreSQL so subsequent actions draw from the exact committed permutation, **but `BlackjackRoundView` never includes `deckCards`**, and masks `dealerCards[1]` as `CardView.hiddenCard()` (`"??"`) until `state == COMPLETED`.

### 6.3 Player Actions (`performAction`)
`performAction` acquires locks in global order: **`Account` -> `BlackjackRound`** (`findByIdAndAccountIdForUpdate`), checks `lastActionIdempotencyKey` for replay safety, and dispatches:

```
                   ┌───► HIT ──► score > 21? ──► COMPLETED (PLAYER_BUST)
                   │          └─ score == 21? ─► Dealer Turn (S17)
                   │
[ PLAYER_TURN ] ───┼───► STAND ────────────────► Dealer Turn (S17)
                   │
                   ├───► DOUBLE_DOWN (2 cards) ─► debit initialBet, draw 1 ─► Bust or Dealer Turn
                   │
                   ├───► SURRENDER (initial 2 cards, 0 actions) ─► COMPLETED, credit 50% (0.5000 * bet)
                   │
                   └───► SPLIT (initial pair, 0 actions) ─► debit initialBet, split into Hand 0 & Hand 1
```

#### Non-Split Actions
- **`HIT`**: Draws `deck[drawIndex++]`. If `score > 21` -> `COMPLETED` (`PLAYER_BUST`). If `score == 21` -> automatically runs `resolveDealerTurnAndSettle(...)`.
- **`STAND`**: Runs `resolveDealerTurnAndSettle(...)`.
- **`DOUBLE_DOWN`**: Only on initial 2-card hand (`playerCards.size() == 2 && !round.isDoubled()`). Debits an extra `initialBet`, sets `totalBet = initialBet * 2`, draws **exactly 1 card**, and either busts or settles against the dealer.
- **`SURRENDER`**: Only when `actions.isEmpty() && playerCards.size() == 2`. Sets `COMPLETED` (`SURRENDER`) and credits `initialBet * 0.5000` (50% refund).

#### `SPLIT` & 2-Hand Index Progression
When `SPLIT` is invoked on an initial pair:
1. Debits another `initialBet` (`totalBet` doubles).
2. Splits `[c0, c1]` into:
   - `hand1` (`activeHandIndex = 0`): `[c0, deck[drawIndex++]]`
   - `hand2` (`activeHandIndex = 1`): `[c1, deck[drawIndex++]]`
3. Sets `round.setSplit(true)` and `round.setActiveHandIndex(0)`.

In `performSplitHandAction(...)`:
- `SPLIT` and `SURRENDER` are disallowed after splitting.
- Actions apply to `activeHand` (`handIndex == 1 ? hand2 : hand1`).
- A hand finishes when the player `STAND`s, `DOUBLE_DOWN`s (draws 1 card), or `HIT`s to `score >= 21`.
- When `handIndex == 0` finishes, `round.setActiveHandIndex(1)` advances play to the second hand without running the dealer yet.
- When `handIndex == 1` finishes, `resolveSplitAndSettle(...)` runs:
  - If **both** hands busted -> `COMPLETED` (`PLAYER_BUST`), `payout = 0`.
  - Otherwise, dealer draws under **S17** (`while (calculateScore(dealerCards) < 17)` — dealer stands on all 17s, both hard and soft).
  - Each non-busted hand that beats the dealer (`dealerScore > 21 || handScore > dealerScore`) adds `bet_i * 2.0000` to `totalPayout`. Ties (pushes) add `0` (Push = Loss house rule).

### 6.4 Lock Ordering & Replay Protection Summary
- **Start:** `Account` -> `GameSeed` -> insert `BlackjackRound`
- **Action:** `Account` -> `BlackjackRound` (no `GameSeed` lock needed since the deck was already shuffled and persisted on `startRound`)
- **Idempotency:** `BlackjackRound.lastActionIdempotencyKey` prevents double-execution on STOMP or HTTP retries, while [`BlackjackController.java`](file:///Users/charancherry/dev/ccWorkSpace/Casino/src/main/java/com/casino/core/game/blackjack/BlackjackController.java) also caches HTTP responses in Redis.

---

## Chapter 7: Build-It-Alone Blueprint

Want to build this provably fair gaming engine from scratch? Follow these steps in order:

1. **Create the Stateless Crypto Core (`ProvablyFairService`):**
   - Use `java.security.SecureRandom` for 32-byte server seeds (`HexFormat.of()`).
   - Implement `hashSeed` with `MessageDigest.getInstance("SHA-256")`.
   - Implement `computeHmacHex` with `Mac.getInstance("HmacSHA256")` over `clientSeed + ":" + nonce` (and `:cursor`).
   - Implement `deriveUniformFloat` using base-256 fractional scaling on 4 unsigned bytes (`b0/256 + b1/65536 + b2/16777216 + b3/4294967296`), clamping `< 1.0`.
   - Build `deriveUniformInt` by mapping `drawIndex` to `(cursor = drawIndex / 8, group = drawIndex % 8)`.
2. **Build the Commit-Reveal Lifecycle (`GameSeed` + `SeedService`):**
   - Store `serverSeed`, `serverSeedHash`, `clientSeed`, `nonce`, `status (ACTIVE/REVEALED)`.
   - Enforce pessimistic lock order `Account -> GameSeed` on `consumeNextNonce` and `rotateSeed`.
   - Never expose `serverSeed` in DTOs while `status == ACTIVE`.
3. **Build the Deterministic Shuffler (`ProvablyFairDeckService`):**
   - Start from a canonical 52-card list and run Fisher-Yates from `i = 51` down to `1` using `deriveUniformInt(..., drawIndex++, i + 1)`.
4. **Extract `GameSettlementService`:**
   - Wrap wallet `BET`, `WIN`, and `REFUND` transactions behind a single service using `:win` and `:refund` idempotency key suffixes.
5. **Implement `DiceGameEngine`:**
   - Map `deriveUniformFloat(hmacHex, 0)` to `[0.00, 99.99]`.
   - Enforce strict `<` / `>` comparisons and `multiplier = 99.00 / winChance` (`HALF_EVEN`).
6. **Implement `BlackjackGameEngine` & `BlackjackHandEvaluator`:**
   - Write pure scoring with Ace `11 -> 1` softening.
   - Persist `deckCards` and `nextDrawIndex` in `BlackjackRound`, but mask `dealerCards[1]` as `"??"` in `BlackjackRoundView` until `COMPLETED`.
   - Implement `HIT`, `STAND`, `DOUBLE_DOWN`, `SURRENDER`, and `SPLIT` (`activeHandIndex` `0 -> 1`) with S17 dealer logic.
7. **Expose `/api/fairness/verify`:**
   - Let any player or automated test verify `SHA-256(serverSeed) == serverSeedHash` and reproduce the exact Dice roll or 52-card deck.

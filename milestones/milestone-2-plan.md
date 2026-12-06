# Milestone 2: Detailed Plan & Granular Scope
**Phase:** Provably Fair Game Engine (Dice)

## Introduction
In real-money and virtual gaming systems, player trust is the single greatest operational challenge. Without cryptographic proof, players suspect that the server alters dice rolls after observing their bet amount or target. 

Milestone 2 implements an industry-standard **Provably Fair Cryptography Engine** based on HMAC-SHA256 commit-reveal schemes (used by top-tier platforms like Stake and Roobet), along with the complete state machine and ledger settlement for the **Classical Dice Game**.

---

## 🏗️ Architectural Resolutions (Research-Backed)

1. **Commit-Reveal Cryptography (HMAC-SHA256)**:
   - **Commitment Phase**: The server generates a cryptographically secure 256-bit random string (`serverSeed`). Before the player bets, the server gives the player $\text{SHA-256}(\text{serverSeed})$. Because SHA-256 is a one-way cryptographic hash, the server cannot alter the seed later without invalidating the hash, and the player cannot deduce the secret seed.
   - **Generation Phase**: Each roll is calculated deterministically as:
     $$\text{HMAC-SHA256}(\text{ServerSeed}, \text{ClientSeed} + ":" + \text{Nonce})$$
     The first 4 bytes of the HMAC digest are converted to a 32-bit unsigned integer and mapped uniformly onto the range $[0.00, 99.99]$.
   - **Reveal Phase**: The player can rotate their seed at any time. Rotating immediately marks the old seed as `REVEALED`, displays the plaintext `serverSeed` to the player, and generates a fresh active seed pair.

2. **Mathematical Model & House Edge**:
   - The game supports **Roll Under** (and Roll Over).
   - Valid target range: $1.00$ to $98.00$.
   - **House Edge**: $1.00\%$ ($99.0\%$ Return-to-Player / RTP).
   - **Multiplier Formula**:
     $$\text{Multiplier} = \frac{100.0 - \text{HouseEdge}}{\text{WinChance}} = \frac{99.0}{\text{WinChance}}$$
   - Precision: Multipliers and payouts are computed with high-precision arithmetic (`BigDecimal`, rounding `HALF_EVEN`).

3. **Atomic Financial Settlement**:
   - The dice roll, ledger deduction, and ledger payout must be strictly atomic.
   - Flow within a single `@Transactional` boundary:
     1. Deduct bet amount from wallet via `WalletService.processTransaction(accountId, betAmount, "BET", idempotencyKey)`.
     2. Atomically increment the `nonce` on the active seed.
     3. Generate the deterministic roll outcome via HMAC-SHA256.
     4. If won: deposit payout via `WalletService.processTransaction(accountId, payout, "WIN", idempotencyKey + "-win")`.
     5. Persist the `DiceBet` audit record.

4. **Public, Zero-Dependency Verification API**:
   - Provide a stateless public endpoint (`GET /api/games/verify`) allowing players or external third parties to input `serverSeed`, `clientSeed`, and `nonce` to independently reproduce the exact roll.

---

## 📋 Granular Milestones

### Milestone 2.1: Provably Fair Cryptographic Core
- **Goal**: Implement the deterministic, tamper-proof randomness engine.
- **Tasks**:
  1. Create `ProvablyFairService`:
     - Secure random seed generator (`SecureRandom`, 64-char hex string).
     - SHA-256 commitment hashing.
     - HMAC-SHA256 roll generator producing exact float $0.00 - 99.99$.
  2. Implement unit tests with standard test vectors to guarantee mathematical uniformity and determinism.

### Milestone 2.2: Game Entities & Seed State Management
- **Goal**: Database layer for cryptographic seeds and bet history.
- **Tasks**:
  1. Create `GameSeed` entity (`id`, `accountId`, `serverSeed`, `serverSeedHash`, `clientSeed`, `nonce`, `status` [ACTIVE / REVEALED], `createdAt`, `revealedAt`).
  2. Create `DiceBet` entity (`id`, `accountId`, `betAmount`, `target`, `condition`, `winChance`, `multiplier`, `rollResult`, `payout`, `won`, `serverSeedHash`, `clientSeed`, `nonce`, `createdAt`).
  3. Create repositories: `GameSeedRepository`, `DiceBetRepository`.
  4. Write seed management service (`SeedService`): fetch/create active seed, rotate seed pair, reveal previous secret.

### Milestone 2.3: Dice Game Engine & Payout Settlement
- **Goal**: Business logic for the dice game, payout math, and ledger integration.
- **Tasks**:
  1. Create DTOs: `DiceBetRequest` (target, condition, betAmount), `DiceBetResponse` (roll, won, payout, newBalance, nonce, serverSeedHash).
  2. Implement `DiceService.playDice(accountId, request, idempotencyKey)`:
     - Validate input ($1.00 \le \text{target} \le 98.00$, $\text{betAmount} > 0$).
     - Calculate multiplier & win chance.
     - Deduct bet from `WalletService`.
     - Increment nonce and compute HMAC roll.
     - Settle winnings if won.
     - Record bet in `dice_bets` audit table.

### Milestone 2.4: REST Controllers & Public Verification API
- **Goal**: Expose endpoints for gameplay, seed inspection/rotation, and fairness verification.
- **Tasks**:
  1. Create `DiceController`:
     - `POST /api/games/dice/bet`: Play dice bet.
     - `GET /api/games/dice/seed`: Get current active seed info (hash, client seed, nonce).
     - `POST /api/games/dice/seed/rotate`: Rotate and reveal seed.
  2. Create `FairnessController`:
     - `GET /api/games/verify`: Stateless verification endpoint for player audits.

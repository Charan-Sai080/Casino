# Chapter 2: Provably Fair Cryptography, Reusable Game Engine, Dice & STOMP Blackjack

In Chapter 1, you built a safe bank (session + ACID wallet). Now you will build **verifiably fair games** without duplicating wallet/fairness logic across games.

---

## 1. Provably Fair Cryptography (`fairness/`)

In a traditional online casino, players have to blindly trust `new Random().nextDouble()`. In a **Provably Fair** system (`ProvablyFairService.java`, `SeedService.java`), the server *commits* to a secret before the bet is placed:

1. **Before Betting (`GET /api/fairness/seeds/active`):**
   - Server generates a 32-byte random `serverSeed` (hex) and stores it in `GameSeed.java`.
   - Server computes `serverSeedHash = SHA-256(serverSeed)` and shows **only the hash** to the player, alongside `clientSeed` (editable by the player) and `nonce` (starts at `0`, increments by `1` on every bet).
2. **During a Bet (`SeedService.consumeSeed`):**
   - Atomically locks the active `GameSeed` row, reads `(serverSeed, clientSeed, nonce)`, and increments `nonce`.
   - Computes `HMAC-SHA256(key = serverSeed, message = clientSeed + ":" + nonce)`.
3. **After Seed Rotation (`POST /api/fairness/seeds/rotate`):**
   - Marks the old seed `ROTATED`, creates a new active seed, and **reveals the plaintext `previousServerSeed`**.
   - Now anyone can call `GET /api/fairness/verify` (or compute locally) to confirm:
     1. `SHA-256(previousServerSeed) == previousServerSeedHash` (proving the server didn't swap the seed after seeing your bet!).
     2. Re-running `HMAC-SHA256(previousServerSeed, clientSeed:nonce)` reproduces the exact dice roll or shuffled Blackjack deck.

### Deterministic Math
- **Dice (`0.00` – `99.99`):** Take the first 4 bytes (or hex chunk) of the HMAC digest, convert to an unsigned integer, and map deterministically into `0..9999`, divided by `100.00`.
- **Blackjack 52-Card Shuffle (`ProvablyFairDeckService.java`):** Use a cursor-indexed **Fisher-Yates shuffle** fed by `HMAC-SHA256(serverSeed, clientSeed:nonce:cursor)` so all 52 cards are uniformly shuffled without modulo bias.

---

## 2. Designing for Reuse: `GameEngine` & `GameSettlementService`

An intermediate Java programmer often copies wallet debit/credit + seed consumption + outbox publishing into `DiceService` and then copies it *again* into `BlackjackService`.

An SWE separates **invariant orchestration** from **game rules**:
- **`GameSettlementService.java`**: Owns the `@Transactional` boundary for debiting the bet (`WalletService`), consuming the seed (`SeedService`), crediting payouts, and publishing `GameResolvedEvent`.
- **`GameEngine.java` (`DiceGameEngine`, `BlackjackGameEngine`):** Pure game logic.

### Dice Math (`DiceGameEngine.java`)
- Player chooses `condition` (`UNDER` or `OVER`), `target` (`1.00` to `98.00`, max 2 decimal places), and `betAmount` (`> 0`, max 4 decimal places).
- **1% House Edge (`99.00` RTP):**
  - `UNDER`: `winChance = target`, wins if `rollResult < target`.
  - `OVER`: `winChance = 99.99 - target`, wins if `rollResult > target`.
  - `multiplier = 99.00 / winChance`.
  - `payout = betAmount * multiplier` (if win) else `0.0000`.

---

## 3. Real-Time Blackjack Over WebSockets & STOMP

### Why Not Plain HTTP Polling?
Blackjack is multi-step (`DEAL` -> `HIT` / `STAND` / `DOUBLE_DOWN` -> Dealer draws). Over WebSockets, the server pushes state changes immediately over a single persistent TCP connection.

### How STOMP Works (`ws/` & `BlackjackController.java`)
1. **Handshake (`WebSocketConfig.java`, `SessionHandshakeInterceptor.java`, `AccountPrincipalHandshakeHandler.java`):**
   - Endpoint: `/ws/casino` (with SockJS fallback).
   - During the HTTP Upgrade handshake, `SessionHandshakeInterceptor` reads the `HttpSession` cookie (`SESSION`), extracts `accountId`, and binds it as the WebSocket `Principal`.
   - Why this matters: When Spring sends to `/user/queue/blackjack`, **only that player's session** receives the message—other players cannot eavesdrop on your hand!
2. **Starting a Round (HTTP `POST /api/games/blackjack/rounds`):**
   - Debits `initialBet`, shuffles the deck with `ProvablyFairDeckService`, deals 2 player cards + 2 dealer cards, saves `BlackjackRound.java`.
   - **Critical Security Rule:** While `state == PLAYER_TURN`, the dealer's second card (hole card) is masked in `BlackjackRoundView.java` as `CardView(code="??", hidden=true)`. Never leak the unmasked card in JSON until the round settles!
3. **Player Actions (STOMP `/app/games/blackjack/action` or HTTP `POST .../actions`):**
   - Validates state transitions (`canHit`, `canStand`, `canDoubleDown`) server-side.
   - On `DOUBLE_DOWN`, debits an additional `initialBet` atomically via `WalletService`, deals 1 card, and automatically transitions to dealer turn.
   - Dealer draws to 17 (`BlackjackHandEvaluator.java`: Ace = 11 or 1).
   - Settles `BLACKJACK` (`2.5x` total return = `3:2`), `WIN` (`2.0x`), `PUSH` (`1.0x`), or `LOSS` (`0.0x`).
4. **Reconnect Recovery (`GET /api/games/blackjack/rounds/active`):**
   - If the player refreshes their browser mid-hand, the frontend calls `/active` (`200` with active `BlackjackRoundView`, or `204 No Content` if idle).

---

## 4. Chapter 2 Solo Verification

1. Place a Dice bet via `curl`, then rotate your seed (`POST /api/fairness/seeds/rotate`) and call `GET /api/fairness/verify` with the revealed `serverSeed`, `clientSeed`, and `nonce` to confirm the exact same `rollResult` comes back.
2. Start a Blackjack round via `POST /api/games/blackjack/rounds` and inspect the raw JSON response: verify dealer card #2 has `"code": "??"` and `"hidden": true`.
3. Send an invalid action (e.g. `HIT` after `COMPLETED`) and verify the server rejects it (`409 Conflict` / `/user/queue/errors`) without altering balance.

# Milestone 3: Detailed Plan & Granular Scope
**Phase:** Real-Time WebSockets & Stateful Game Engine (Blackjack)

## Introduction
Milestone 2 validated our **Provably Fair Cryptography** and **Atomic Wallet Settlement** using **Dice** — a single-step synchronous game (`Bet → Roll → Settle`).

Milestone 3 introduces the next major tier of distributed backend engineering:
1. **Stateful, Multi-Turn Game State Machines** (Blackjack: `CREATED → BETTING → DEALING → PLAYER_TURN → DEALER_TURN → RESOLVING → COMPLETED`).
2. **Real-Time Server-Authoritative WebSockets (STOMP)** with session authentication, private user queues, public/table broadcasts, heartbeats, and seamless reconnect state recovery.
3. **Reusable Card & Deck Infrastructure** (`com.casino.core.game.card`) built on `ProvablyFairService.deriveUniformInt(...)` so **Baccarat** and future card games reuse the exact same provably fair Fisher-Yates deck shuffler.

---

## 🎯 Scope & Classification
- **Classification:** Core Distributed Real-Time Subsystem
- **Key Complexity Drivers:**
  - **Information Hiding (Anti-Cheat):** Unlike Dice, Blackjack spans multiple user turns. The server MUST persist the full deck/dealer hole card internally in PostgreSQL/Redis while strictly redacting the dealer's face-down card from all REST/WebSocket DTOs until `DEALER_TURN` / `COMPLETED`.
  - **Strict State Machine Transitions:** Invalid actions (e.g., `HIT` after `STAND` or `COMPLETED`, `DOUBLE_DOWN` after `HIT`, or acting on another player's round) must be atomically rejected.
  - **Financial Atomicity Across Turns:** Initial bet (`BET`), `DOUBLE_DOWN` (`BET`), natural Blackjack `3:2`, standard `WIN` (`2x`), and `PUSH` (`REFUND`) must all reconcile cleanly in `wallet_transactions` with idempotency protection.
  - **WebSocket Authentication & Reconnect Recovery:** WebSocket handshakes must validate the same Redis-backed `HttpSession` cookie (`account_id`) used by REST endpoints, and reconnecting clients must pull authoritative round state rather than trusting browser memory.

---

## ❓ Open Scope Questions / Default Assumptions
1. **Table Topology (Default Recommendation: Single-Player Authoritative Table first, Multi-Seat Table Ready):**
   - *Default:* Start M3 with **Single-Player Authoritative Blackjack** over WebSocket + REST recovery (cleanly proving multi-turn state machines, hidden hole card masking, STOMP auth/push, and reconnect recovery without turn-timer edge cases), OR support **Multi-Seat Tables** (`Table #42`, turn timer, seat join/leave) right in M3.
2. **Blackjack Ruleset (Default Recommendation):**
   - Core actions: `HIT`, `STAND`, `DOUBLE_DOWN` (1x extra debit, 1 card, auto-stand).
   - Payouts: Natural Blackjack **3:2** (`2.5000x` return), Standard Win **1:1** (`2.0000x` return), Push **1:1** (`REFUND` transaction), Dealer stands on all 17s (`S17`). (Pair `SPLIT` and `INSURANCE` deferred unless explicitly requested.)

---

## 📋 Granular Milestones

### Milestone 3.1: Reusable WebSocket & STOMP Infrastructure (`com.casino.core.ws`)
- **Goal:** Establish authenticated, server-authoritative WebSocket transport with presence and reconnect support.
- **Tasks:**
  1. Configure Spring WebSocket + STOMP message broker (`/topic`, `/queue`, `/app`, `/user`) with heartbeat scheduling.
  2. Build `HttpSessionHandshakeInterceptor` / `Principal` binding so every WebSocket connection maps strictly to its authenticated Redis `HttpSession` `account_id` (rejecting unauthenticated handshakes).
  3. Build `WebSocketPresenceService` (tracks connect/disconnect events and active user sessions) and `GameEventPublisher` (reusable STOMP push helper for `/user/queue/...` and `/topic/...`).
  4. Integration tests for authenticated vs rejected WebSocket handshakes and message delivery.

### Milestone 3.2: Reusable Card & Provably Fair Shuffle Core (`com.casino.core.game.card`)
- **Goal:** Create game-agnostic playing cards, hand evaluation primitives, and deterministic Fisher-Yates deck shuffling.
- **Tasks:**
  1. Create `Suit`, `Rank`, `Card` models (reusable across Blackjack and Baccarat).
  2. Create `ProvablyFairDeckService` using `ProvablyFairService.deriveUniformInt(serverSeed, clientSeed, nonce, drawIndex, remaining)` to perform deterministic Fisher-Yates shuffles over a 52-card deck (or 6-deck shoe).
  3. Unit tests verifying zero duplicate cards, deterministic replay from `(serverSeed, clientSeed, nonce)`, and statistical shuffle coverage.

### Milestone 3.3: Blackjack State Machine, Persistence & Settlement (`com.casino.core.game.blackjack`)
- **Goal:** Build the authoritative multi-step Blackjack engine with hidden hole card protection and ledger settlement.
- **Tasks:**
  1. Define `BlackjackState` (`BETTING`, `DEALING`, `PLAYER_TURN`, `DEALER_TURN`, `RESOLVING`, `COMPLETED`), `BlackjackAction` (`HIT`, `STAND`, `DOUBLE_DOWN`), and `BlackjackOutcome` (`PLAYER_BLACKJACK`, `PLAYER_WIN`, `DEALER_WIN`, `PUSH`, `PLAYER_BUST`, `DEALER_BUST`).
  2. Create `BlackjackRound` entity (`blackjack_rounds` table: deck/drawn card indices, player hand, dealer hand, state, bet amount, doubled flag, payout, seed snapshots, idempotency key) with `@Version` / `PESSIMISTIC_WRITE` row locking so concurrent `HIT`/`STAND` clicks cannot race.
  3. Extend `GameSettlementService` with `refundPush(...)` (`"REFUND"` transaction type) and `BlackjackHandEvaluator` (soft/hard Ace calculation, natural 21 detection, bust detection).
  4. Implement `BlackjackGameEngine`:
     - `startRound(accountId, betAmount, idempotencyKey)`: debit bet, consume nonce, shuffle provably fair deck, deal initial 4 cards (player 2, dealer 2 with 2nd hidden), resolve immediate natural Blackjacks (`3:2` or `PUSH`), or enter `PLAYER_TURN`.
     - `performAction(accountId, roundId, action, actionIdempotencyKey)`: validate owner + `PLAYER_TURN`, reject invalid state transitions, process `HIT` / `STAND` / `DOUBLE_DOWN` (locking `Account -> BlackjackRound`), run dealer AI (`S17`) when turn ends, settle win/refund, transition to `COMPLETED`.
     - `getActiveOrRecentRound(accountId, roundId)`: authoritative state snapshot for reconnects (masks dealer hole card while `PLAYER_TURN`).

### Milestone 3.4: Real-Time Endpoints, Reconnection & Fairness Verification
- **Goal:** Expose WebSocket STOMP + REST endpoints for gameplay, reconnect state recovery, and card-shuffle verification.
- **Tasks:**
  1. Create `BlackjackController` (REST for initial/reconnect snapshots + history, and/or STOMP `@MessageMapping` handlers for `/app/games/blackjack/start` & `/app/games/blackjack/action` pushing real-time `BlackjackRoundView` to `/user/queue/blackjack`).
  2. Extend `FairnessController` (`/api/fairness/verify?gameType=BLACKJACK`) to verify the dealt deck / initial cards deterministically from `(serverSeed, clientSeed, nonce)`.
  3. Comprehensive unit, state-transition, concurrency, and WebSocket integration tests (`mvn clean test`).

---

## ⚠️ Key Risks & Mitigations
1. **Hole Card Leakage:** Returning full `BlackjackRound` entity or unfiltered dealer list over REST/WS allows browser DevTools inspection to cheat.
   - *Mitigation:* Always map through a strict `BlackjackRoundView.from(round)` DTO that replaces unrevealed dealer card #2 with a `HIDDEN` placeholder until `state == COMPLETED`.
2. **Concurrent Action Race Conditions (Double-Click `HIT` or `DOUBLE_DOWN`):**
   - *Mitigation:* Pessimistic lock on `BlackjackRound` (`SELECT ... FOR UPDATE`) + action sequence/idempotency check inside `@Transactional`, plus `Account -> BlackjackRound` lock order for `DOUBLE_DOWN`.
3. **Disconnected Mid-Round State Loss:**
   - *Mitigation:* Persist all round state in PostgreSQL (and optionally mirror hot view in Redis); reconnecting clients call `GET /api/games/blackjack/rounds/{id}` (or STOMP `@SubscribeMapping`) to reconstruct UI deterministically.

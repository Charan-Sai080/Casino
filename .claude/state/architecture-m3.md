# Milestone 3: Architecture & Reusable Real-Time Game Framework
**Scope:** Reusable STOMP WebSockets + Reusable Provably Fair Deck/Card Engine + Authoritative Single-Player Blackjack

---

## 1. Architectural Vision: Reusable Real-Time & Card Primitives

Milestone 3 expands CasinoCore from synchronous single-turn HTTP games (`Dice`) to **multi-turn, server-authoritative stateful games over WebSockets (`Blackjack`)**, while keeping transport and card primitives 100% reusable for future games (`Baccarat`, `Roulette`, multi-seat tables).

```text
┌─────────────────────────────────────────────────────────────────────────────┐
│                        Transport Layer (REST + STOMP WS)                    │
│  REST: BlackjackController (/api/games/blackjack/*) [Start/Action/Reconnect]│
│  STOMP: /ws/casino (HttpSession Cookie Auth) -> /user/queue/blackjack       │
└───────────────────────────────┬──────────────────────────┬──────────────────┘
                                │                          │
                                ▼                          ▼
┌──────────────────────────────────────────┐   ┌──────────────────────────────┐
│  Blackjack Domain & State Machine        │   │  Reusable WS Infrastructure  │
│  - BlackjackGameEngine                   │   │  - WebSocketConfig (STOMP)   │
│  - BlackjackHandEvaluator                │   │  - SessionHandshakeAuth      │
│  - BlackjackRound (PESSIMISTIC_WRITE)    │──▶│  - WebSocketPresenceService  │
│  - BlackjackRoundView (Masks Hole Card)  │   │  - GameEventPublisher        │
└──────────┬──────────────────┬────────────┘   └──────────────────────────────┘
           │                  │
           ▼                  ▼
┌────────────────────────┐  ┌─────────────────────────────────────────────────┐
│ Reusable Card Core     │  │ Reusable Fairness & Settlement (From M2)        │
│ - Card, Suit, Rank     │  │ - SeedService (ACTIVE -> REVEALED, Nonce Lock)  │
│ - ProvablyFairDeckSvc  │─▶│ - ProvablyFairService.deriveUniformInt(...)     │
│   (Fisher-Yates Deck)  │  │ - GameSettlementService (BET, WIN, +REFUND)     │
└────────────────────────┘  └─────────────────────────────────────────────────┘
```

### Package & Module Map (`com.casino.core`)
1. **`com.casino.core.ws`** *(100% Game-Agnostic WebSocket Infrastructure)*
   - `WebSocketConfig`: `@EnableWebSocketMessageBroker`, `/ws/casino` STOMP endpoint, `/topic` & `/queue` simple broker with heartbeats (`10000ms`), `/app` application prefix, `/user` user-destination prefix.
   - `SessionHandshakeInterceptor` + `AccountPrincipalHandshakeHandler`: Extracts `"account_id"` from Spring's Redis-backed `HttpSession` during the HTTP `101` Upgrade handshake via `SessionAccountHelper.parseAccountId(...)`, rejects unauthenticated upgrades (`401`), and binds `Principal.getName() == accountId.toString()`.
   - `WebSocketPresenceService`: Listens to `SessionConnectedEvent` / `SessionDisconnectEvent` and tracks active WebSocket session counts per `accountId`.
   - `GameEventPublisher`: Thin reusable helper wrapping `SimpMessagingTemplate` (`sendToUser(accountId, destination, payload)` and `broadcast(topic, payload)`).
2. **`com.casino.core.game.card`** *(Reusable Across Blackjack & Baccarat)*
   - `Suit` (`CLUBS`, `DIAMONDS`, `HEARTS`, `SPADES`), `Rank` (`TWO`..`ACE`), `Card(Rank, Suit)` with compact 2-char code (`"AS"`, `"TD"`, `"9H"`).
   - `ProvablyFairDeckService`: Deterministic Fisher-Yates 52-card shuffle powered by `ProvablyFairService.deriveUniformInt(serverSeed, clientSeed, nonce, drawIndex, remaining)`.
3. **`com.casino.core.game`** *(Shared Settlement Extension)*
   - Add `refundPush(UUID accountId, BigDecimal amount, GameType gameType, UUID roundId, String baseIdempotencyKey)` to `GameSettlementService` recording `"REFUND"` with key `baseIdempotencyKey + ":refund"`.
4. **`com.casino.core.game.blackjack`** *(Authoritative Blackjack Engine)*
   - `BlackjackState`, `BlackjackAction`, `BlackjackOutcome`, `BlackjackHandEvaluator`, `BlackjackRound`, `BlackjackRoundRepository`, `BlackjackGameEngine`, `BlackjackController`, and DTOs (`BlackjackRoundView` with strict dealer hole-card masking).

---

## 2. Reusable WebSocket & STOMP Protocol (`com.casino.core.ws`)

### Handshake Authentication (Zero Token Leakage)
Because CasinoCore uses `spring-session-data-redis` (`HttpOnly` `SESSION` cookie), browsers and STOMP clients automatically send the session cookie during the initial HTTP `Upgrade: websocket` request:
1. `SessionHandshakeInterceptor.beforeHandshake(...)`:
   - Reads `ServletServerHttpRequest.getServletRequest().getSession(false)`.
   - Extracts `"account_id"` via `SessionAccountHelper.parseAccountId(...)`.
   - If `null`: sets response status `HttpStatus.UNAUTHORIZED` (`401`) and returns `false` (connection refused before upgrade).
   - If valid: stores `accountId` in WebSocket handshake attributes and returns `true`.
2. `AccountPrincipalHandshakeHandler.determineUser(...)`:
   - Returns `() -> accountId.toString()`, enabling Spring STOMP `/user/queue/*` private routing!

### Messaging Channels & Reconnect Recovery
- **Endpoint:** `ws://<host>/ws/casino` (plus SockJS fallback if needed; raw WebSocket enabled by default for standard STOMP clients and integration tests).
- **Server-to-Client Private Push:** `/user/queue/blackjack` — pushed whenever a round starts or mutates via `startRound` or `performAction`.
- **Client-to-Server Commands (Dual REST + STOMP Support):**
  - **REST:** `POST /api/games/blackjack/rounds` (start), `POST /api/games/blackjack/rounds/{roundId}/actions` (`HIT`/`STAND`/`DOUBLE_DOWN`), `GET /api/games/blackjack/rounds/active`, `GET /api/games/blackjack/rounds/{roundId}`, `GET /api/games/blackjack/history`.
  - **STOMP:** `@MessageMapping("/games/blackjack/start")` and `@MessageMapping("/games/blackjack/action")` delegate to the exact same `BlackjackGameEngine` methods and push `BlackjackRoundView` to `/user/queue/blackjack` (and `@MessageExceptionHandler` pushes sanitized errors to `/user/queue/errors`).
  - **Why support both REST + STOMP push?** REST handles `Idempotency-Key` headers cleanly on initial bets/reconnect fetches, while any state change from either REST or STOMP pushes the authoritative `BlackjackRoundView` over WebSocket to all active tabs for that `accountId`!

---

## 3. Reusable Card & Provably Fair Shuffle Algorithm (`ProvablyFairDeckService`)

### Deterministic Fisher-Yates Deck Shuffle
1. Start with canonical 52-card list sorted by `Suit` (`CLUBS, DIAMONDS, HEARTS, SPADES`) then `Rank` (`TWO..ACE`).
2. Loop `i` from `51` down to `1` (`drawIndex = 0` to `50`):
   ```java
   int j = provablyFairService.deriveUniformInt(serverSeed, clientSeed, nonce, drawIndex++, i + 1);
   Collections.swap(deck, i, j);
   ```
3. **Why this is mathematically airtight & reusable:**
   - Every `(serverSeed, clientSeed, nonce)` produces a **permutation of 52 distinct cards** (zero duplicate cards, unlike naive random card draws with replacement).
   - `drawIndex = 0..50` spans HMAC cursors `0..6` via `ProvablyFairService.deriveUniformInt`, reusing the exact audited cryptographic code from Milestone 2.
   - Dealing order takes from index `0, 1, 2, ...`:
     - Index `0`: Player Card 1
     - Index `1`: Dealer Card 1 *(Upcard)*
     - Index `2`: Player Card 2
     - Index `3`: Dealer Card 2 *(Hole Card — hidden until `COMPLETED`)*
     - Subsequent hits/dealer draws consume `4, 5, 6, ...`.
   - **Public Verification Extension:** `GET /api/fairness/verify?gameType=BLACKJACK&serverSeed=...&clientSeed=...&nonce=...` returns `VerificationResponse` with `initialDeckPreview` (first 10 cards in deal order, or full 52-card codes) so players can verify every dealt card after rotating seeds!

---

## 4. Blackjack State Machine & Rules (`BlackjackGameEngine`)

### Valid State Transitions
```text
  [CREATED] ──▶ [BETTING] ──▶ [DEALING]
                                  │
             ┌────────────────────┴────────────────────┐
             ▼ (Natural 21 by Player or Dealer)         ▼ (No Natural 21)
        [RESOLVING] ──▶ [COMPLETED]               [PLAYER_TURN]
                                                       │
                             ┌─────────────────────────┼───────────────────────┐
                             ▼ HIT (<=21)              ▼ HIT (>21 Bust)        ▼ STAND / DOUBLE_DOWN
                       [PLAYER_TURN]              [RESOLVING]             [DEALER_TURN]
                                                       │                       │ (Draw while < 17, S17)
                                                       ▼                       ▼
                                                  [COMPLETED] ◀────────── [RESOLVING]
```
- **Persisted Rest States:** Rounds rest in PostgreSQL as `PLAYER_TURN` or `COMPLETED` (while `BETTING`, `DEALING`, `DEALER_TURN`, `RESOLVING` execute atomically inside `@Transactional` transitions and are rejected if an invalid action arrives while `COMPLETED`).
- **Rule Specifications:**
  - **Hand Evaluation (`BlackjackHandEvaluator`):** Face cards (`J, Q, K`) = `10`; `2..10` = face value; `Ace` = `11` or `1` (maximize `<= 21`). `isBlackjack()` = `score == 21 && cards.size() == 2`.
  - **Initial Deal Outcomes:**
    - Both Player & Dealer have natural Blackjack $\rightarrow$ `PUSH` (`refundPush` `1.0000x`).
    - Only Player has natural Blackjack $\rightarrow$ `PLAYER_BLACKJACK` (`creditWin` `2.5000x` = **3:2** payout!).
    - Only Dealer has natural Blackjack $\rightarrow$ `DEALER_WIN` (`0.0000` payout).
    - Neither has natural Blackjack $\rightarrow$ enter `PLAYER_TURN`.
  - **Player Actions (Valid ONLY in `PLAYER_TURN`):**
    - `HIT`: Draw next card. If `score > 21` $\rightarrow$ `PLAYER_BUST` (`COMPLETED`, payout `0.0000`). If `score == 21` $\rightarrow$ auto-advance to `DEALER_TURN` (player cannot profitably hit on 21!) and resolve.
    - `STAND`: Advance to `DEALER_TURN`, dealer draws until `score >= 17` (`S17`: stands on soft and hard 17), then resolve (`DEALER_BUST`, `PLAYER_WIN`, `DEALER_WIN`, or `PUSH`).
    - `DOUBLE_DOWN`: Allowed ONLY when `playerCards.size() == 2 && !doubled`. Debits additional `initialBet` (`"BET"`), sets `doubled = true`, `totalBet = initialBet * 2`, deals 1 card: if `> 21` $\rightarrow$ `PLAYER_BUST`, else runs `DEALER_TURN` & resolves (`2.0000x * totalBet` on win, `1.0000x * totalBet` on push).

---

## 5. Database Design: `blackjack_rounds` (PostgreSQL)

| Column | Type | Constraints / Notes |
| :--- | :--- | :--- |
| `id` | `UUID` | PK (`Persistable<UUID>`, pre-assigned `roundId` matching `wallet_transactions.round_id`) |
| `account_id` | `UUID` | FK $\rightarrow$ `accounts(id)`, `NOT NULL` |
| `seed_id` | `UUID` | FK $\rightarrow$ `game_seeds(id)`, `NOT NULL` |
| `initial_bet` | `NUMERIC(19,4)` | `NOT NULL`, `> 0` |
| `total_bet` | `NUMERIC(19,4)` | `NOT NULL`, `> 0` |
| `payout` | `NUMERIC(19,4)` | `NOT NULL` (`0.0000` until resolved win/push) |
| `doubled` | `BOOLEAN` | `NOT NULL`, default `false` |
| `state` | `VARCHAR(24)` | `NOT NULL` (`PLAYER_TURN`, `COMPLETED`) |
| `outcome` | `VARCHAR(24)` | Nullable until `COMPLETED` |
| `deck_cards` | `VARCHAR(256)` | `NOT NULL` — 52 comma-separated codes (`"AS,KH,..."`), **NEVER exposed in DTOs** |
| `next_draw_index` | `INT` | `NOT NULL` |
| `player_cards` | `VARCHAR(256)` | `NOT NULL` |
| `dealer_cards` | `VARCHAR(256)` | `NOT NULL` (hole card masked in DTO until `COMPLETED`) |
| `action_history` | `VARCHAR(512)` | `NOT NULL` (comma-separated actions e.g. `"HIT,STAND"`) |
| `action_count` | `INT` | `NOT NULL` (number of actions applied) |
| `server_seed_hash` | `VARCHAR(64)` | `NOT NULL` |
| `client_seed` | `VARCHAR(64)` | `NOT NULL` |
| `nonce` | `BIGINT` | `NOT NULL` |
| `idempotency_key` | `VARCHAR(128)` | Nullable (`UNIQUE` per `(account_id, idempotency_key)`) |
| `last_action_idempotency_key` | `VARCHAR(128)` | Nullable (deduplicates repeated action retries) |
| `version` | `BIGINT` | `@Version` optimistic lock alongside `PESSIMISTIC_WRITE` |
| `created_at` | `TIMESTAMPTZ` | `NOT NULL` |
| `updated_at` | `TIMESTAMPTZ` | `NOT NULL` |
| `completed_at` | `TIMESTAMPTZ` | Nullable until `COMPLETED` |

**Constraints & Indexes:**
- `uq_blackjack_rounds_seed_nonce` on `(seed_id, nonce)`
- `uq_blackjack_rounds_account_idempotency` on `(account_id, idempotency_key)`
- `idx_blackjack_rounds_account_state` on `(account_id, state)`
- `idx_blackjack_rounds_account_created` on `(account_id, created_at)`

---

## 6. Global Lock Ordering & Deadlock Prevention

Extending Milestone 2's strict global lock hierarchy to include `blackjack_rounds`:
```text
1. Account Row       (AccountRepository.findByIdForUpdate)
2. GameSeed Row      (GameSeedRepository.findActiveByAccountIdForUpdate)
3. BlackjackRound    (BlackjackRoundRepository.findByIdAndAccountIdForUpdate)
```
- `startRound(...)`: Locks `Account` (`debitBet`) $\rightarrow$ `GameSeed` (`consumeNextNonce`) $\rightarrow$ inserts `BlackjackRound`.
- `performAction(...)`: Locks `Account` (`accountRepository.findByIdForUpdate`) **first**, then locks `BlackjackRound` (`findByIdAndAccountIdForUpdate`) **second**. Because `DOUBLE_DOWN` also calls `debitBet` (re-entering the already-locked `Account` row inside the same transaction), **deadlocks are impossible**.
- **One Active Round Per Account Guard (Optional/Clean Rule):** Optionally limit a user to one `PLAYER_TURN` round at a time or allow concurrent independent `roundId`s; allowing a clean `GET /api/games/blackjack/rounds/active` returning the latest `PLAYER_TURN` round (and optionally preventing starting a second `PLAYER_TURN` round if one is active, or returning the active list) — keeping **at most 1 active `PLAYER_TURN` round per account** avoids abandoned half-played hands and makes reconnect UX deterministic!

---

## 7. API Contracts

### REST (`BlackjackController` — `/api/games/blackjack`)
1. `POST /api/games/blackjack/rounds` (Requires session `account_id` + `Idempotency-Key` header)
   - Body: `{ "betAmount": 100.00 }` (`@NotNull @Positive @Digits(integer=15, fraction=4)`)
   - Returns `200 OK` `BlackjackRoundView` AND pushes it to `/user/queue/blackjack`.
2. `POST /api/games/blackjack/rounds/{roundId}/actions` (Requires session `account_id` + `Idempotency-Key` header)
   - Body: `{ "action": "HIT" | "STAND" | "DOUBLE_DOWN" }`
   - Returns `200 OK` `BlackjackRoundView` AND pushes it to `/user/queue/blackjack`.
3. `GET /api/games/blackjack/rounds/active` (Requires session `account_id`)
   - Reconnect recovery endpoint: returns `200 OK` `BlackjackRoundView` of the active `PLAYER_TURN` round (or `204 No Content` if none active).
4. `GET /api/games/blackjack/rounds/{roundId}` (Requires session `account_id`)
   - Returns `200 OK` `BlackjackRoundView` (only if owned by `accountId`, else `400`/`404`).
5. `GET /api/games/blackjack/history?page=0&size=20` (Requires session `account_id`)
   - Returns `Page<BlackjackRoundView>`.

### Hole-Card-Safe DTO (`BlackjackRoundView`)
```json
{
  "roundId": "uuid",
  "state": "PLAYER_TURN",
  "outcome": null,
  "initialBet": 100.0000,
  "totalBet": 100.0000,
  "payout": 0.0000,
  "doubled": false,
  "newBalance": 9900.0000,
  "playerCards": [
    { "code": "AS", "rank": "ACE", "suit": "SPADES", "hidden": false },
    { "code": "9D", "rank": "NINE", "suit": "DIAMONDS", "hidden": false }
  ],
  "playerScore": 20,
  "dealerCards": [
    { "code": "KC", "rank": "KING", "suit": "CLUBS", "hidden": false },
    { "code": "??", "rank": null, "suit": null, "hidden": true }
  ],
  "dealerScore": 10,
  "actions": [],
  "canHit": true,
  "canStand": true,
  "canDoubleDown": true,
  "serverSeedHash": "64-char-hex",
  "clientSeed": "player-seed",
  "nonce": 1,
  "createdAt": "...",
  "completedAt": null
}
```

### Verification API Extension (`FairnessController`)
- `GET /api/fairness/verify?gameType=BLACKJACK&serverSeed=...&clientSeed=...&nonce=...`:
  - `VerificationResponse` remains backward-compatible for `DICE` (`rollResult` populated, `deck` null/`@JsonInclude(NON_NULL)`), and for `BLACKJACK` returns `deck` (shuffled 52-card codes from `ProvablyFairDeckService`).

---

## 8. Risks & Future Evolution
- **Single-Node Broker vs Multi-Pod Broadcasts:** Milestone 3 uses Spring's in-memory STOMP simple broker (`/topic`, `/queue`) cleanly for single-node authoritative gameplay. When adding multi-seat tables and horizontal scaling after MVP/hosting, `GameEventPublisher` is the single seam where we swap in Redis Pub/Sub or RabbitMQ STOMP relay (`enableStompBrokerRelay`) with **zero changes to `BlackjackGameEngine` or controllers**.
- **Dealer AI Variants:** `BlackjackHandEvaluator` + dealer loop (`S17`) is isolated so future house rules (`H17`, `SPLIT`, `INSURANCE`) require only localized changes.

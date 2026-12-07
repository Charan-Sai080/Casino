# CasinoCore: Frontend ↔ Backend Integration Contract (v1.0)
**Source of Truth:** Verified directly against `src/main/java/com/casino/core/**` (Milestones 1–5).

---

## 1. Transport, Session & Security Rules

### A. Anonymous Cookie Authentication (`spring-session-data-redis`)
- **Cookie:** `SESSION` (`HttpOnly`, managed automatically by the browser).
- **Fetch / XHR Requirement:** Every HTTP request MUST include `credentials: 'include'`.
- **Vite Dev Proxy (Local):** Proxy `/api` $\rightarrow$ `http://localhost:8080` and `/ws` $\rightarrow$ `ws://localhost:8080` (`ws: true`) so cookies remain **same-origin** (`localhost:5173`).
- **Bootstrap Flow on App Load:**
  1. Call `GET /api/wallet/balance`.
  2. If `200 OK` $\rightarrow$ session is active; store balance.
  3. If `401 Unauthorized` $\rightarrow$ call `POST /api/sessions` (creates new `Account` with `10000.0000` credits and sets `SESSION` cookie), then fetch `GET /api/wallet/balance`.
- **Note on `POST /api/sessions`:**
  - New session response (`200 OK`): `{ "account_id": "<uuid>", "message": "Session created successfully" }`.
  - If called when a session already exists (`200 OK`): `{ "message": "Session already exists" }` (does **not** include `account_id`; if you need `accountId` later, read it from `GET /api/stats/me`).

### B. Idempotency & Correlation Headers
- **`Idempotency-Key` (Required on `POST /api/games/dice/bet`, `POST /api/games/blackjack/rounds`, `POST /api/games/blackjack/rounds/{roundId}/actions`; Recommended on `POST /api/wallet/transactions`):**
  - Generate `crypto.randomUUID()` **once per user click/intent** (max 128 chars).
  - If a network timeout occurs, **reuse the exact same key** on retry so Redis `idempotency:*` replays the original `200 OK` response without double-charging.
  - On `409 Conflict` (in-flight lock `PENDING`), wait ~300ms and retry with the same key or refresh active state.
- **`X-Correlation-ID`:** Automatically echoed on every HTTP response for debugging.

### C. Rate Limiting & Error Payloads
- **Rate Limit Headers (on `/api/**` except `/api/metrics/**`):**
  - `X-RateLimit-Limit`, `X-RateLimit-Remaining`.
  - On `429 Too Many Requests`: includes `Retry-After` (seconds) and JSON body:
    `{ "error": "Rate limit exceeded. Please retry later." }`
  - Tiers: `POST /api/wallet/**` & `POST /api/games/**` = `30/60s`; `STANDARD` reads = `120/60s`.
- **Domain & Validation Errors (`GlobalExceptionHandler`):**
  - `400 Bad Request` (`IllegalArgumentException`, `InsufficientFundsException`, `@Valid` errors, missing `Idempotency-Key`, sanitized `DataIntegrityViolationException`) $\rightarrow$ **plain text string** body (`text/plain`).
  - `409 Conflict` (`IllegalStateException` from invalid Blackjack transitions or Redis `SETNX` lock) $\rightarrow$ **plain text string** (or empty body on Redis `SETNX` lock `409`).
  - **Frontend Rule:** Always parse error bodies safely via `await res.text()`, attempting `JSON.parse` for `{ error }` (`429`) and falling back to the raw text (`400`/`409`).

---

## 2. REST API Contract

### A. Session & Wallet
| Method & Path | Auth | Request | Response (`200 OK`) |
| :--- | :--- | :--- | :--- |
| `POST /api/sessions` | Public | *(none)* | `{ "account_id": "uuid", "message": "..." }` |
| `GET /api/wallet/balance` | Cookie | *(none)* | Number (`BigDecimal`, e.g. `10000.0000`) |
| `POST /api/wallet/transactions` | Cookie | `{ "amount": number (>0), "type": "DEPOSIT" \| "WITHDRAWAL" \| "BET" \| "WIN", "idempotencyKey"?: string }` + optional `Idempotency-Key` header | Number (`newBalance`) |

### B. Provably Fair & Verification (`/api/fairness`)
| Method & Path | Auth | Request / Query | Response (`200 OK`) |
| :--- | :--- | :--- | :--- |
| `GET /api/fairness/seeds/active` | Cookie | *(none)* | `SeedResponse`: `{ seedId, serverSeed: null, serverSeedHash, clientSeed, nonce, status: "ACTIVE", createdAt, revealedAt: null }` |
| `POST /api/fairness/seeds/rotate` | Cookie | Optional `{ "nextClientSeed"?: string (<=64) }` | `SeedRotationResponse`: `{ revealedSeed: SeedResponse (with plaintext serverSeed!), activeSeed: SeedResponse }` |
| `PUT /api/fairness/seeds/client` | Cookie | `{ "clientSeed": string (1..64, @NotBlank) }` | `SeedResponse` |
| `GET /api/fairness/verify` | **Public** | `?gameType=DICE\|BLACKJACK&serverSeed=...&clientSeed=...&nonce=0` | `VerificationResponse`: `{ gameType, serverSeedHash, hmacHex, rollResult? (Dice), deck? (Blackjack 52 codes) }` |

### C. Dice (`/api/games/dice`)
| Method & Path | Auth | Request | Response (`200 OK`) |
| :--- | :--- | :--- | :--- |
| `POST /api/games/dice/bet` | Cookie + `Idempotency-Key` | `{ "betAmount": number (>0, <=4 dec), "target": number (1.00..98.00, <=2 dec), "condition": "UNDER" \| "OVER" }` | `DiceBetResponse`: `{ betId, betAmount, target, condition, winChance, multiplier, rollResult, won, payout, newBalance, serverSeedHash, clientSeed, nonce, createdAt }` |
| `GET /api/games/dice/history` | Cookie | `?page=0&size=20` (`size` `1..100`) | Spring `Page<DiceBetHistoryItem>` (`content[]` omits `newBalance`) |

- **Client-Side Preview Formula (Must Match Backend Exactly):**
  - `UNDER`: `winChance = target`, wins if `rollResult < target`
  - `OVER`: `winChance = 99.99 - target`, wins if `rollResult > target`
  - `multiplier = 99.00 / winChance` (1% house edge)

### D. Blackjack (`/api/games/blackjack`)
| Method & Path | Auth | Request | Response (`200 OK` / `204`) |
| :--- | :--- | :--- | :--- |
| `POST /api/games/blackjack/rounds` | Cookie + `Idempotency-Key` | `{ "betAmount": number (>0, <=15 int, <=4 dec) }` | `BlackjackRoundView` (also pushed over STOMP!) |
| `POST /api/games/blackjack/rounds/{roundId}/actions` | Cookie + `Idempotency-Key` | `{ "action": "HIT" \| "STAND" \| "DOUBLE_DOWN" }` | `BlackjackRoundView` (also pushed over STOMP!) |
| `GET /api/games/blackjack/rounds/active` | Cookie | *(none)* | `200 OK` `BlackjackRoundView` OR `204 No Content` |
| `GET /api/games/blackjack/rounds/{roundId}` | Cookie | *(none)* | `BlackjackRoundView` |
| `GET /api/games/blackjack/history` | Cookie | `?page=0&size=20` | Spring `Page<BlackjackRoundView>` (`newBalance` is `null` on history items) |

- **`BlackjackRoundView` Shape:**
  - `state`: `"PLAYER_TURN" | "COMPLETED"`
  - `outcome`: `null | "PLAYER_BLACKJACK" | "PLAYER_WIN" | "DEALER_WIN" | "PUSH" | "PLAYER_BUST" | "DEALER_BUST"`
  - `playerCards` / `dealerCards`: `Array<{ code: string, rank: string | null, suit: string | null, hidden: boolean }>`
    *(When `state === "PLAYER_TURN"`, `dealerCards[1]` is `{ code: "??", rank: null, suit: null, hidden: true }` and `dealerScore` is upcard-only.)*
  - Action flags: `canHit`, `canStand`, `canDoubleDown` (drive button disabled states directly from these flags!).

### E. Stats, Leaderboard & Audit (`/api/stats`, `/api/leaderboard`, `/api/audit`)
| Method & Path | Auth | Query | Response (`200 OK`) |
| :--- | :--- | :--- | :--- |
| `GET /api/stats/me` | Cookie | *(none)* | `AccountStatsSummaryResponse`: `{ accountId, totalBets, totalWins, totalWagered, totalPayout, netProfit, biggestPayout, byGame: PlayerStatsDto[] }` |
| `GET /api/leaderboard` | **Public** | `?metric=NET_PROFIT\|WAGERED&limit=10` (`1..100`) | `Array<{ rank, accountId, score }>` |
| `GET /api/audit/events` | Cookie | `?page=0&size=20` | Spring `Page<AuditLogDto>` |

> **Async Eventual Consistency Note:** Stats, Leaderboard, and Audit are updated asynchronously via PostgreSQL Outbox $\rightarrow$ RabbitMQ workers. After a bet finishes, refresh `/api/stats/me` or `/api/leaderboard` after a short ~300–500ms delay (or on tab visit).

---

## 3. Real-Time STOMP WebSocket Contract (`/ws/casino`)

- **Connect URL:** `ws://<host>/ws/casino` (browser automatically sends `SESSION` cookie; unauthenticated upgrades fail with `401`).
- **Heartbeats:** `10000ms` incoming & outgoing.
- **Subscribe Channels:**
  - `/user/queue/blackjack` $\rightarrow$ receives `BlackjackRoundView` JSON whenever a round starts or updates (via either REST or STOMP!).
  - `/user/queue/errors` $\rightarrow$ receives `{ "error": "sanitized message" }` on STOMP errors.
- **Send Channels (Optional in addition to REST):**
  - `/app/games/blackjack/start`: header `Idempotency-Key` (optional/recommended), body `{ "betAmount": 50 }`
  - `/app/games/blackjack/action`: header `Idempotency-Key` (optional/recommended), body `{ "roundId": "uuid", "action": "HIT" | "STAND" | "DOUBLE_DOWN" }`
- **Reconnect Recovery:** On STOMP `onConnect` (initial or reconnect), always call `GET /api/games/blackjack/rounds/active` + `GET /api/wallet/balance` so the UI never holds stale state.

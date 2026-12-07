# Chapter 5: Solo Build Checklist, Debugging Playbook & SWE Interview Prep

Building a full-stack distributed project alone is how you turn "I watched a tutorial" into real engineering confidence. Use this checklist and debugging playbook as you build and test on your own.

---

## 1. Solo Build Verification Checklist

Do not move to the next stage until every box in your current stage is checked:

- [ ] **Stage 1 (Infra & Ledger):** `docker compose up -d` starts Postgres, Redis, and RabbitMQ cleanly. `./mvnw test` passes all wallet, idempotency, and multi-threaded concurrency tests.
- [ ] **Stage 2 (Provably Fair & Dice):** Rotating a seed reveals `previousServerSeed`, and `GET /api/fairness/verify` reproduces the exact Dice `rollResult`.
- [ ] **Stage 3 (STOMP Blackjack):** `POST /api/games/blackjack/rounds` masks dealer hole card (`"??"`, `hidden: true`). WebSocket `/app/games/blackjack/action` pushes `BlackjackRoundView` only to `/user/queue/blackjack` of the owning session.
- [ ] **Stage 4 (Outbox & Workers):** Placing a bet writes an `OutboxEvent` in the same DB transaction, `OutboxRelayService` publishes to RabbitMQ, and `GET /api/stats/me`, `GET /api/leaderboard`, and `GET /api/audit/events` reflect the settled round without duplicates.
- [ ] **Stage 5 (Observability & Contract):** `./scripts/inspect-contract.sh` and `./scripts/run-live-simulation.sh` pass against your live Docker stack.
- [ ] **Stage 6 (Frontend):** `cd casino-frontend && npm run build` exits `0` with zero missing assets, and manual browser play across `/dice`, `/blackjack`, `/fairness`, and `/stats` updates balance and history cleanly.

---

## 2. Common Solo-Builder Bugs & How to Debug Them

| Symptom | Root Cause | How to Diagnose & Fix |
|---|---|---|
| `401 Unauthorized` loop on React mount | Missing `withCredentials: true` or direct `localhost:8080` call bypassing Vite proxy | Check DevTools -> Network -> Request Headers for `Cookie: SESSION=...` and ensure Axios uses `/api` via `vite.config.js`. |
| STOMP connects, then immediately drops or receives nothing | `AccountPrincipalHandshakeHandler` didn't find `accountId` in `HttpSession` | Ensure `POST /api/sessions` completed *before* opening `SockJS('/ws/casino')`, and verify `/ws` proxy has `ws: true`. |
| Balance becomes `null` after playing Blackjack | Overwriting Zustand `balance` with `newBalance` from `GET /api/games/blackjack/history` | Only update store balance when `roundView.newBalance != null`, or call `refreshBalance()`. |
| `400` or `409` displays `[object Object]` in toast | `429` returns JSON `{ error }`, while `400`/`409` return plain text | Normalize errors in one helper (`extractApiError` in `src/lib/api.js`). |
| Stats or Leaderboard never updates after a bet | RabbitMQ listener didn't start or Outbox stayed `PENDING` | Check Docker logs (`docker compose logs rabbitmq`), `outbox_events` table status, and `dead_letter_events` table. |

---

## 3. How to Present CasinoCore in SWE Interviews

When an interviewer asks *"Tell me about a challenging project you built"*, focus on **architecture decisions and trade-offs**, not UI colors:

1. **Financial Correctness Under Concurrency:**
   *"To prevent double-spend race conditions on concurrent bets, I used an append-only double-entry ledger (`WalletTransaction`) paired with PostgreSQL `PESSIMISTIC_WRITE` row locks and client-supplied `Idempotency-Key` headers."*
2. **Reliable Event-Driven Architecture:**
   *"Instead of dual-writing to Postgres and RabbitMQ (which risks lost stats or phantom events on partial failure), I implemented the Transactional Outbox pattern (`OutboxEvent` + `OutboxRelayService`) with idempotent consumers (`ProcessedEvent` deduplication) and a Dead-Letter Queue."*
3. **Authoritative Real-Time State & Security:**
   *"For Blackjack, all game state and deck shuffling live server-side. Session-authenticated STOMP queues (`/user/queue/blackjack`) prevent players from seeing each other's hands, and the dealer's hole card is masked (`??`) in the DTO until settlement."*
4. **Verifiable Fairness:**
   *"Outcomes are deterministically derived from `HMAC-SHA256(serverSeed, clientSeed:nonce)` with SHA-256 pre-commitment before betting and full verification after seed rotation."*

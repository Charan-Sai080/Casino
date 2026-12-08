# Task Board

## ✅ Completed (Backend MVP: Milestones 1–5 + Tools)

- **Milestones 1–5:** Core Ledger, Sessions, Provably Fair Dice, WebSocket STOMP Blackjack, RabbitMQ Outbox/Workers, Rate Limiting, Prometheus, Admin Dashboard — **199/199 tests + 51/51 live Docker checks**
- **Contract & Sim Tools:** `./scripts/inspect-contract.sh` (`docs/api-contract.generated.json`) & `./scripts/run-live-simulation.sh`

---

## 🎨 Phase 2: Player-Facing Frontend (`casino-frontend/`)

### Dependency Graph
```text
F1.1 (Vite + Tailwind v4 + shadcn Scaffold)
  ├──▶ F1.2 (Assets Staging + Sound Helper)
  │       ├──▶ F2.1 (Dice3D + DicePage + History)
  │       └──▶ F3.1 (Card.jsx + STOMP Hook) ──▶ F3.2 (BlackjackPage + History)
  └──▶ F1.3 (API Client + Zustand Store + Layout/Wallet)
          ├──▶ F2.1
          ├──▶ F3.2
          ├──▶ F4.1 (FairnessPage + Verifier)
          └──▶ F4.2 (StatsPage + Leaderboard + Audit + Final Build/Audit)
```

---

### 🟢 In Progress

#### Task F1.1: Vite + React 19 + Tailwind v4 + shadcn/ui Scaffold & Proxy
- **Goal:** Bootstrap `casino-frontend/` with exact dependencies, Tailwind v4 `@theme` tokens, Google Fonts, and Vite `/api` + `/ws` proxy.
- **Scope:** `casino-frontend/package.json`, `vite.config.js`, `index.html`, `src/index.css`, `src/components/ui/*`
- **Acceptance Criteria:**
  - All dependencies from `milestones/frontend-assets.md` installed cleanly.
  - `shadcn/ui` (`new-york`) components (`button`, `card`, `input`, `slider`, `table`, `badge`, `tabs`, `dialog`, `sonner`) installed.
  - `npm run build` exits `0`.

---

### 🔒 Blocked (Waiting on Dependencies)

#### Task F1.2: Asset Staging & Audio Utility
- **Goal:** Download open-source card SVGs (`github.com/jackyroben/playing-cards-png-svg`) and stage/handle dice, chips, felt texture, and muted-by-default sound helper (`src/lib/sound.js`).
- **Dependencies:** F1.1
- **Acceptance Criteria:**
  - All 52 `{rank}-{suit}.svg` + `back.svg` present in `casino-frontend/src/assets/cards/`.
  - `sound.js` mutes by default, plays at volume `0.3` when unmuted, and fails gracefully if an audio file is missing.

#### Task F1.3: Contract-Strict API Client, Zustand Store & App Shell
- **Goal:** Build `src/lib/api.js` (Axios `withCredentials: true`, `Idempotency-Key`, error normalizer), `src/store/useCasinoStore.js`, `Layout.jsx` (`Header` + felt vignette + `WalletDialog`), and React Router 7 shell.
- **Dependencies:** F1.1, F1.2
- **Acceptance Criteria:**
  - Session bootstrap calls `GET /api/wallet/balance` $\rightarrow$ `401` $\rightarrow$ `POST /api/sessions`.
  - Wallet modal supports `DEPOSIT` / `WITHDRAWAL` via `POST /api/wallet/transactions`; `npm run build` passes.

#### Task F2.1: Dice 3D Component, Betting Form & History (`/dice`)
- **Goal:** Build `Dice3D.jsx` (Framer Motion `1.5s` spin) and `DicePage.jsx` (RHF + Zod matching backend `1.00..98.00` & 4-decimal rules, chip quick-bets, live multiplier preview, paginated history).
- **Dependencies:** F1.2, F1.3
- **Acceptance Criteria:**
  - Matches `DiceBetRequest` / `DiceBetResponse` / `DiceBetHistoryItem` contract; `npm run build` passes.

#### Task F3.1: SVG Card Component & STOMP WebSocket Hook
- **Goal:** Build `Card.jsx` (`CardView` $\rightarrow$ SVG mapping + suit colors) and `useBlackjackSocket.js` (`@stomp/stompjs` `/ws/casino`, `/user/queue/blackjack`, `/user/queue/errors`, `10000ms` heartbeats, reconnect recovery).
- **Dependencies:** F1.2, F1.3
- **Acceptance Criteria:**
  - Handles hidden hole card (`"??"` $\rightarrow$ `back.svg`) and reconnects via `GET /api/games/blackjack/rounds/active`.

#### Task F3.2: Authoritative Blackjack Table & History (`/blackjack`)
- **Goal:** Build `BlackjackPage.jsx` with Start Round, `HIT` / `STAND` / `DOUBLE_DOWN` bound strictly to `canHit` / `canStand` / `canDoubleDown`, outcome banners, and paginated history.
- **Dependencies:** F3.1
- **Acceptance Criteria:**
  - Matches `BlackjackRoundView` contract (including `newBalance: null` on history items); `npm run build` passes.

#### Task F4.1: Provably Fair Panel & Stateless Verifier (`/fairness`)
- **Goal:** Build `FairnessPage.jsx` (`font-mono` seed hashes, client seed update, seed rotation reveal, and Dice + 52-card Blackjack verification).
- **Dependencies:** F1.3
- **Acceptance Criteria:**
  - Matches `/api/fairness/seeds/*` and `/api/fairness/verify` contracts; `npm run build` passes.

#### Task F4.2: Player Stats, Leaderboard & Audit Log (`/stats`) + Final Audit
- **Goal:** Build `StatsPage.jsx` (`/api/stats/me`, `/api/leaderboard`, `/api/audit/events`), run holistic Reviewer audit + `npm run build` + live full-stack check.
- **Dependencies:** F2.1, F3.2, F4.1

---

### Milestone 6: Manual Oracle Cloud VPS Deployment & HTTPS (`cherrys-casino.work.gd`)

- **M6.1:** OCI VCN + OS Firewall, SSH & Server Prep (Docker, Nginx, Certbot, Swap)
- **M6.2:** DNSEXIT `A` Record Update & Propagation Check (`cherrys-casino.work.gd`)
- **M6.3:** Clone Repo, Configure `.env.prod`, Start Postgres/Redis/RabbitMQ + Spring Boot (`prod`)
- **M6.4:** Build `casino-frontend/dist/` & Configure Nginx (`/`, `/api/`, `/ws/`)
- **M6.5:** Obtain Let's Encrypt TLS Certificate (`certbot --nginx`) & Verify Auto-Renewal
- **M6.6:** Live HTTPS End-to-End Verification (Dice + STOMP Blackjack + Fairness + Stats)

---

### Milestone 7: Mobile-First UX & Responsive Polish (Planned)

- **M7.1:** Two-Row Mobile Bet Control (Full-width `16px` `<Input>` + 5-button grid for `[-step]`, `[+step]`, `1/2`, `2x`, `MAX`)
- **M7.2:** Mobile Header, Blackjack Touch Action Grid & Responsive History/Stats Tables
- **M7.3:** `375×812` / `390×844` Viewport Verification & Auto-Deploy via CI/CD

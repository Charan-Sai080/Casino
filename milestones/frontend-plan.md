# Phase 2: Player-Facing Frontend Plan (`casino-frontend/`)
**Stack:** React 19 + Vite 6 + Tailwind CSS v4 + shadcn/ui (`new-york`) + Zustand + React Router 7 + Axios + `@stomp/stompjs` + Framer Motion + React Hook Form + Zod + Sonner
**Specs:**
- **API & STOMP Contract:** `docs/api-contract.generated.json` & `milestones/frontend-backend-contract.md`
- **Assets & Design Tokens:** `milestones/frontend-assets.md`

---

## 🎯 Frontend Goals
1. **Zero-Friction Onboarding:** Visitor opens the app $\rightarrow$ auto-receives anonymous Redis-backed `SESSION` cookie + `10,000.0000` credits (`GET /api/wallet/balance` $\rightarrow$ `401` $\rightarrow$ `POST /api/sessions`).
2. **Contract-Strict Data Exchange:** Axios client (`withCredentials: true`) attaches `crypto.randomUUID()` `Idempotency-Key` headers on bets/actions, parses both plain-text `400`/`409` errors and JSON `429` (`Retry-After`) errors, and proxies `/api` & `/ws` through Vite.
3. **Production Casino UX:** Seamless green-felt vignette layout (`Playfair Display` + `Inter` + `JetBrains Mono`), subtle muted-by-default sound effects, SVG playing cards, 3D animated Dice, and casino chip quick-bets.

---

## 📋 Granular Frontend Milestones

### F1: Scaffold, Design System, Assets & Session/Wallet Shell
- Scaffold `casino-frontend/` via Vite (`react`), install all specified dependencies + `shadcn/ui` (`button`, `card`, `input`, `slider`, `table`, `badge`, `toast`/`sonner`, `tabs`, `dialog`).
- Configure `vite.config.ts` proxy (`/api` $\rightarrow$ `http://localhost:8080`, `/ws` $\rightarrow$ `ws://localhost:8080`), Google Fonts in `index.html`, Tailwind v4 `@theme` tokens + `.casino-bg` / `.casino-vignette` in `src/index.css`.
- Stage/download assets into `src/assets/` (`cards/`, `dice/`, `chips/`, `textures/`, `sounds/`) per `frontend-assets.md`.
- Build `src/lib/api.js` (Axios client, `Idempotency-Key` helper, error normalizer), `src/lib/sound.js` (muted-by-default audio player), and `src/store/useCasinoStore.js` (Zustand: `accountId`, `balance`, `soundEnabled`, `bootstrapSession`, `refreshBalance`).
- Build Layout shell (`Header` with live balance, chip icon, sound toggle, navigation tabs: **Dice**, **Blackjack**, **Fairness**, **Stats & Leaderboard**, plus **Wallet** deposit/top-up modal).

### F2: Dice Game & History Page (`/dice`)
- Build `Dice3D.jsx` (CSS 3D cube / Framer Motion `1.5s` spin landing on `Math.ceil(rollResult / 100 * 6)`).
- Build `DicePage.jsx` using React Hook Form + Zod matching backend constraints (`betAmount > 0` max 4 decimals, `target` `1.00..98.00` max 2 decimals, `UNDER`/`OVER`), live Win Chance & Multiplier preview (`99.00 / winChance`), chip quick-bet buttons, `Idempotency-Key` bet execution (`POST /api/games/dice/bet`), toast feedback, and paginated history table (`GET /api/games/dice/history`).

### F3: Real-Time Blackjack Table (`/blackjack`)
- Build `Card.jsx` mapping `CardView` (`rank`, `suit`, `hidden`) to `src/assets/cards/{rank}-{suit}.svg` or `back.svg` + suit color score badges.
- Build `useBlackjackSocket.js` (`@stomp/stompjs` connecting to `/ws/casino`, subscribing to `/user/queue/blackjack` and `/user/queue/errors` with `10000ms` heartbeats, auto-recovering via `GET /api/games/blackjack/rounds/active` on connect/reconnect).
- Build `BlackjackPage.jsx`: Start Round form (`POST /api/games/blackjack/rounds`), animated Dealer & Player hands, `HIT` / `STAND` / `DOUBLE_DOWN` buttons bound strictly to `canHit` / `canStand` / `canDoubleDown`, outcome banner (`3:2` Blackjack, Win, Push, Bust), and paginated Blackjack history (`GET /api/games/blackjack/history`).

### F4: Provably Fair Panel, Stats, Leaderboard & Audit (`/fairness`, `/stats`)
- Build `FairnessPage.jsx`: active seed viewer (`GET /api/fairness/seeds/active` in `font-mono`), `clientSeed` editor (`PUT /api/fairness/seeds/client`), seed rotation & revealed `serverSeed` display (`POST /api/fairness/seeds/rotate`), and public stateless verifier (`GET /api/fairness/verify` for both `DICE` and `BLACKJACK` 52-card deck).
- Build `StatsPage.jsx`: `AccountStatsSummaryResponse` cards + per-game breakdown (`GET /api/stats/me`), Global Leaderboard (`GET /api/leaderboard?metric=NET_PROFIT|WAGERED`), and scoped Audit Log table (`GET /api/audit/events`).
- Verify `npm run build` + end-to-end manual/browser test against the live Docker backend!

# Chapter 4: From HTML & CSS to React 19, Tailwind v4 & STOMP Frontend

You already know HTML and CSS. That means you already understand the DOM, semantic tags, Flexbox/Grid, and styling. Modern frontend engineering (`casino-frontend/`) simply adds **component composition (React)**, **utility-first CSS tokens (Tailwind v4)**, and **strict API/WebSocket state management**.

---

## 1. Bridging HTML/CSS/Java -> React & Modern JS

### JavaScript Concepts Mapped to Java
- **ES Modules (`import`/`export`)**: Like Java `import` + `public class`, except files export functions/components directly.
- **`const` / `let`**: Prefer `const` (like Java `final` reference).
- **`async` / `await` & `Promise`**: Think of a `Promise` like Java's `CompletableFuture<T>`. `await api.get('/wallet/balance')` pauses that async function until the HTTP response arrives without freezing the browser UI thread.
- **Destructuring (`const { balance, setBalance } = useCasinoStore()`)**: Unpacks fields from an object in one line.

### HTML/CSS Mapped to React + Tailwind v4
- **JSX (`src/pages/DicePage.jsx`)**: HTML-like syntax inside JavaScript functions. Use `className="..."` instead of `class="..."`, and `{expression}` to render dynamic data.
- **Tailwind CSS v4 (`src/index.css`)**: Instead of writing separate `.btn-gold { background: #d4af37; }` rules, you define design tokens once in `@theme` (`--color-felt`, `--color-gold`, `--color-win`, `--color-lose`, `--font-heading`, `--font-mono`) and apply utility classes (`bg-gold text-felt-dark font-heading`).
- **`shadcn/ui` (`src/components/ui/`)**: Accessible, unstyled-first components (Button, Dialog, Tabs, Slider, Table, Sonner toasts) copied directly into your codebase so you own every line.

---

## 2. Vite Proxy: Avoiding Cookie & CORS Headaches in Dev

In production, frontend and backend often share an origin. In local development, Vite runs on `http://localhost:5173` while Spring Boot runs on `http://localhost:8080`.
If the browser calls `http://localhost:8080` directly, cross-origin `SameSite` cookie rules can block your `SESSION` cookie!

**Fix (`casino-frontend/vite.config.js`):**
```js
server: {
  proxy: {
    '/api': { target: 'http://localhost:8080', changeOrigin: true },
    '/ws':  { target: 'ws://localhost:8080', ws: true, changeOrigin: true },
  },
}
```
Now the React app calls `/api/wallet/balance` and `/ws/casino` on `localhost:5173`, and Vite transparently forwards them to Spring Boot!

---

## 3. Contract-Strict Data Layer (`api.js` & `useCasinoStore.js`)

1. **Axios Client (`src/lib/api.js`):**
   - `withCredentials: true` ensures the `SESSION` cookie is always included.
   - `createIdempotencyKey()` (`crypto.randomUUID()`) generates a fresh UUID per user click on mutating endpoints (`postWalletTransaction`, `placeDiceBet`, `startBlackjackRound`, `performBlackjackAction`).
   - `extractApiError(err)` normalizes backend error shapes: `429` returns JSON `{ error }`, while `400`/`404`/`409` return plain text strings.
2. **Global Store (`src/store/useCasinoStore.js`):**
   - Zustand holds `accountId`, `balance`, `isMuted`, and `walletModalOpen`.
   - `bootstrapSession()` runs on app mount (`App.jsx`):
     1. Calls `GET /api/wallet/balance`.
     2. If `401 Unauthorized`, calls `POST /api/sessions` to create an anonymous session cookie, then re-fetches `GET /api/wallet/balance`.
     3. Calls `GET /api/stats/me` if `accountId` isn't populated yet.

---

## 4. Building the Four Player Views

1. **Dice (`/dice` — `DicePage.jsx` + `Dice3D.jsx`):**
   - Uses `react-hook-form` + `zod` to enforce the exact backend constraints (`betAmount > 0` with `<= 4` decimals; `target` `1.00..98.00` with `<= 2` decimals) **before** even hitting the network.
   - Live client-side preview (`winChance`, `multiplier = 99.00 / winChance`, `potentialPayout`).
   - `Dice3D.jsx` animates a 6-face CSS 3D cube with Framer Motion (`1.5s`) and settles on the face matching `rollResult`.
2. **Blackjack (`/blackjack` — `BlackjackPage.jsx`, `Card.jsx`, `useBlackjackSocket.js`):**
   - `Card.jsx` maps `CardView` (`hidden: true` or `"??"` -> `/cards/back.svg`; otherwise `/cards/{rank}-{suit}.svg` across all 52 SVGs in `public/cards/`).
   - `useBlackjackSocket.js` connects `@stomp/stompjs` over `SockJS('/ws/casino')` with `10000ms` heartbeats, subscribes to `/user/queue/blackjack` and `/user/queue/errors`, publishes actions to `/app/games/blackjack/action`, and calls `GET /api/games/blackjack/rounds/active` + `refreshBalance()` on `onConnect` for seamless page-refresh recovery.
   - Falls back to REST `POST /api/games/blackjack/rounds/{id}/actions` if WebSocket is momentarily disconnected.
   - **Important Contract Trap:** `GET /api/games/blackjack/history` returns `newBalance: null` on historical rounds—never overwrite Zustand `balance` from history items!
3. **Provably Fair (`/fairness` — `FairnessPage.jsx`):**
   - Displays active `serverSeedHash`, lets players edit `clientSeed` (`PUT /api/fairness/seeds/client`) or rotate seeds (`POST /api/fairness/seeds/rotate`) to reveal `previousServerSeed`.
   - Reads URL query params (`?type=DICE|BLACKJACK&serverSeedHash=...&clientSeed=...&nonce=...`) from Dice/Blackjack history verify links and calls `GET /api/fairness/verify`.
4. **Stats, Leaderboard & Audit (`/stats` — `StatsPage.jsx`):**
   - Renders `GET /api/stats/me` KPIs (`netProfit`, `totalWagered`, `totalPayout`, `byGame`), `GET /api/leaderboard` (`NET_PROFIT` / `WAGERED`), and paginated `GET /api/audit/events`.

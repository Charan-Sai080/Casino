# Book 5: React 19, Tailwind CSS v4 & Frontend Engineering

> **Series:** CasinoCore Complete Engineering Curriculum (Book 5 of 7)  
> **Target Audience:** Teammates who know basic HTML/CSS or backend code and want to master modern React frontend engineering, plus anyone rebuilding the CasinoCore UI from scratch.  
> **Core Files Covered:** `casino-frontend/package.json`, `casino-frontend/vite.config.js`, `casino-frontend/index.html`, `casino-frontend/src/index.css`, `casino-frontend/src/App.jsx`, `casino-frontend/src/lib/api.js`, `casino-frontend/src/lib/sound.js`, `casino-frontend/src/lib/utils.js`, `casino-frontend/src/store/useCasinoStore.js`, `casino-frontend/src/hooks/useBlackjackSocket.js`, `casino-frontend/src/components/{Layout,Dice3D,Card,ResultFeedback}.jsx`, `casino-frontend/src/pages/{DicePage,BlackjackPage,FairnessPage,StatsPage}.jsx`.

---

## 1. Mental Model: From HTML/CSS/JS to React 19 & JSX

If you have only ever written plain HTML, CSS, and vanilla JavaScript (`document.getElementById(...).innerText = ...`), React requires one fundamental shift in thinking:

- **Vanilla JS is imperative:** You manually find DOM nodes and mutate them step-by-step whenever data changes.
- **React is declarative:** You write a function that takes **state** (data) and returns **JSX** (a description of what the UI should look like for that state). When state changes, React re-runs the function, diffs the virtual DOM against the real DOM, and updates only what changed.

### How the Browser Boots CasinoCore
1. The browser loads [index.html](file:///Users/charancherry/dev/ccWorkSpace/Casino/casino-frontend/index.html), which sets `<html lang="en" class="dark">`, loads Google Fonts (`Playfair Display`, `Inter`, `JetBrains Mono`), and contains a single empty mount point:
   ```html
   <body class="bg-felt-dark text-white font-body antialiased">
     <div id="root"></div>
     <script type="module" src="/src/main.jsx"></script>
   </body>
   ```
2. `/src/main.jsx` mounts `<App />` into `#root`.
3. [App.jsx](file:///Users/charancherry/dev/ccWorkSpace/Casino/casino-frontend/src/App.jsx) wraps the app in `<BrowserRouter>` (`react-router` v7), renders `<Toaster richColors position="top-right" />` (`sonner`), wraps pages in [Layout.jsx](file:///Users/charancherry/dev/ccWorkSpace/Casino/casino-frontend/src/components/Layout.jsx), and routes `/dice`, `/blackjack`, `/fairness`, and `/stats` (with `/` and `*` redirecting to `/dice`).

### HTML vs. JSX Quick Bridge
| Plain HTML | React JSX | Why |
|---|---|---|
| `class="bg-felt"` | `className="bg-felt"` | `class` is a reserved keyword in JavaScript. |
| `for="betAmount"` | `htmlFor="betAmount"` | `for` is a reserved keyword in JavaScript. |
| `onclick="roll()"` | `onClick={handleRoll}` | Passes a JS function reference, not a string. |
| `<div style="perspective: 700px">` | `<div style={{ perspective: '700px' }}>` | Double braces: outer `{}` enters JS expression, inner `{}` is a JS object. |

---

## 2. Vite 6 Build Tooling, Dev Proxies & the `globalThis` Polyfill

In production, Nginx serves static files from `casino-frontend/dist/` and proxies `/api/` and `/ws/` to Spring Boot on `127.0.0.1:8080`. During local development, Vite runs its own dev server on `http://localhost:5173`, while Spring Boot runs on `http://localhost:8080`.

If the React app on `:5173` called `http://localhost:8080/api/...` directly, the browser would treat it as **cross-origin** (CORS) and could block `HttpOnly` session cookies. [vite.config.js](file:///Users/charancherry/dev/ccWorkSpace/Casino/casino-frontend/vite.config.js) solves this by proxying both REST and WebSockets through `:5173`:

```js
export default defineConfig({
  plugins: [react(), tailwindcss()],
  define: {
    global: 'globalThis',
  },
  resolve: {
    alias: {
      '@': path.resolve(__dirname, './src'),
    },
  },
  server: {
    proxy: {
      '/api': {
        target: 'http://localhost:8080',
        changeOrigin: true,
      },
      '/ws': {
        target: 'ws://localhost:8080',
        ws: true,
        changeOrigin: true,
      },
    },
  },
});
```

### Key Takeaways from `vite.config.js`
1. **`define: { global: 'globalThis' }`:** Legacy Node-oriented browser libraries (specifically `sockjs-client` in `package.json`) reference Node's `global` variable, which does not exist in browsers. Defining `global` as `'globalThis'` at build time prevents a fatal `ReferenceError: global is not defined`.
2. **`resolve.alias['@']`:** Maps `@/lib/api` cleanly to `./src/lib/api` so deep relative imports like `../../../lib/api` are never needed.
3. **`ws: true` on `/ws`:** Tells Vite's HTTP proxy to forward WebSocket `Upgrade` handshakes to `ws://localhost:8080`.

---

## 3. Tailwind CSS v4 `@theme` Design Tokens & `shadcn/ui`

CasinoCore uses **Tailwind CSS v4** (`@tailwindcss/vite` + `tailwindcss` `^4` in [package.json](file:///Users/charancherry/dev/ccWorkSpace/Casino/casino-frontend/package.json)). Unlike Tailwind v3, which required a separate `tailwind.config.js` file, Tailwind v4 configures custom design tokens directly in CSS using `@theme` inside [index.css](file:///Users/charancherry/dev/ccWorkSpace/Casino/casino-frontend/src/index.css):

```css
@import "tailwindcss";

@theme {
  --color-felt: #1a5c38;
  --color-felt-dark: #0d3b24;
  --color-gold: #d4af37;
  --color-gold-light: #f0d060;
  --color-win: #27ae60;
  --color-lose: #c0392b;
  --color-card-back: #8b0000;
  --font-heading: "Playfair Display", serif;
  --font-body: "Inter", sans-serif;
  --font-mono: "JetBrains Mono", monospace;
}
```

Defining `--color-felt` and `--font-heading` in `@theme` automatically generates utility classes like `bg-felt`, `bg-felt-dark/80`, `text-gold`, `border-gold/30`, `text-win`, `text-lose`, `font-heading`, and `font-mono`.

In addition, [index.css](file:///Users/charancherry/dev/ccWorkSpace/Casino/casino-frontend/src/index.css) defines:
- `.casino-bg` (tiled `/textures/felt-green-512.jpg` over `var(--color-felt-dark)`) and `.casino-vignette` (radial edge darkening), applied in [Layout.jsx](file:///Users/charancherry/dev/ccWorkSpace/Casino/casino-frontend/src/components/Layout.jsx).
- Global CSS rules hiding native browser increment/decrement arrows on `<input type="number">` (`::-webkit-inner-spin-button`, `appearance: textfield`) so our custom `-step` / `+step` buttons stay clean.

### `shadcn/ui` & `cn()`
Instead of installing an opaque component library, `shadcn/ui` copies accessible **Radix UI** (`radix-ui`) primitives directly into `src/components/ui/` (`button.jsx`, `card.jsx`, `dialog.jsx`, `input.jsx`, `slider.jsx`, `badge.jsx`, `table.jsx`, `tabs.jsx`). Every component merges Tailwind classes safely using `cn()` in [utils.js](file:///Users/charancherry/dev/ccWorkSpace/Casino/casino-frontend/src/lib/utils.js):
```js
export function cn(...inputs) {
  return twMerge(clsx(inputs));
}
```
`clsx` handles conditional class names, and `tailwind-merge` resolves conflicts (e.g., if a caller passes `px-6` to a component that defaults to `px-4`, `twMerge` keeps `px-6` instead of leaving both).

---

## 4. API Client (`api.js`) & Global Session State (`useCasinoStore.js`)

### Axios Configuration & Idempotency ([api.js](file:///Users/charancherry/dev/ccWorkSpace/Casino/casino-frontend/src/lib/api.js))
All REST calls go through a single Axios instance:
```js
const api = axios.create({
  baseURL: '/api',
  withCredentials: true,
  headers: {
    'Content-Type': 'application/json',
  },
});
```
- **`withCredentials: true`:** Ensures the browser sends the `HttpOnly` session cookie on every request.
- **`createIdempotencyKey()`:** Calls `crypto.randomUUID()` once per user click and attaches it as the `Idempotency-Key` header on `POST /wallet/transactions`, `POST /games/dice/bet`, `POST /games/blackjack/rounds`, and `POST /games/blackjack/rounds/{roundId}/actions`. If a user double-clicks or a network retry occurs, the backend returns the cached response instead of debiting twice.
- **`extractApiError(err)`:** Normalizes heterogeneous backend error formats into a clean string for `sonner` toasts:
  - `429` Rate Limit responses arrive as JSON `{ error: "..." }` (or stringified JSON).
  - `400`, `404`, `409` responses often arrive as plain-text strings from Spring Boot's `GlobalExceptionHandler`.
  - Network/timeout errors fall back to `err.message`.

### Zustand Store & `bootstrapSession()` ([useCasinoStore.js](file:///Users/charancherry/dev/ccWorkSpace/Casino/casino-frontend/src/store/useCasinoStore.js))
Zustand replaces heavy Redux boilerplate with a single hook (`useCasinoStore`). On app load, `App.jsx` calls `bootstrapSession()`:
1. Sets `isBootstrapping: true`.
2. Calls `GET /api/wallet/balance`.
3. If the browser has no valid session cookie yet, the backend returns **`401`**. `bootstrapSession()` catches `401`, calls `POST /api/sessions` (which creates a guest account with `1000.0000` credits and sets the `HttpOnly` session cookie), captures `account_id`, and retries `GET /api/wallet/balance`.
4. Sets `balance`, `accountId`, and `isBootstrapping: false`.
5. If `accountId` wasn't returned (e.g., an existing session cookie was reused), it calls `getMyStats()` in a best-effort `try/catch` to populate `accountId` for leaderboard highlighting in `StatsPage.jsx`.

---

## 5. Real-Time Blackjack WebSockets (`useBlackjackSocket.js`)

Blackjack uses **REST for dealing/recovery** and **STOMP over WebSockets for low-latency Hit/Stand/Double/Split/Surrender actions**, with automatic REST fallback if the socket drops.

In [useBlackjackSocket.js](file:///Users/charancherry/dev/ccWorkSpace/Casino/casino-frontend/src/hooks/useBlackjackSocket.js):
1. **Dynamic Protocol:** Computes `ws:` or `wss:` from `window.location.protocol` and connects to `${wsProtocol}//${window.location.host}/ws/casino`.
2. **Subscriptions on Connect:**
   - `/user/queue/blackjack`: Receives authoritative `BlackjackRoundView` JSON updates.
   - `/user/queue/errors`: Receives STOMP error payloads parsed via `parseSocketErrorMessage()`.
3. **Reconnect Recovery:** Immediately inside `onConnect`, the hook calls `getActiveBlackjackRound()` and `useCasinoStore.getState().refreshBalance()` so a page refresh or brief Wi-Fi drop restores any in-progress hand seamlessly.
4. **The `useRef` Callback Pattern:** `onRoundUpdate` and `onSocketError` are stored in `onRoundUpdateRef` and `onSocketErrorRef` so the WebSocket `useEffect(..., [])` only connects **once** on mount instead of tearing down and reconnecting whenever parent state re-renders.
5. **Dual-Path `handleAction` in [BlackjackPage.jsx](file:///Users/charancherry/dev/ccWorkSpace/Casino/casino-frontend/src/pages/BlackjackPage.jsx):**
   - `sendAction(roundId, action)` publishes to `/app/games/blackjack/action` with an `Idempotency-Key` header and returns `true` if connected.
   - If `sendAction` returns `false` (socket disconnected), `BlackjackPage` transparently falls back to `performBlackjackAction()` over REST.

---

## 6. Forms, Zod Validation, Dynamic Bet Steps & Analytics Pages

### React Hook Form + Zod ([DicePage.jsx](file:///Users/charancherry/dev/ccWorkSpace/Casino/casino-frontend/src/pages/DicePage.jsx), [BlackjackPage.jsx](file:///Users/charancherry/dev/ccWorkSpace/Casino/casino-frontend/src/pages/BlackjackPage.jsx))
Every bet form validates input before hitting the backend:
```js
const diceBetSchema = z.object({
  betAmount: z.coerce
    .number({ invalid_type_error: 'Enter a valid whole number' })
    .int('Bet must be a whole number (no decimals)')
    .min(1, 'Minimum bet is 1'),
  condition: z.enum(['UNDER', 'OVER']),
  target: z.coerce
    .number({ invalid_type_error: 'Enter a valid target' })
    .min(1.0, 'Target must be at least 1.00')
    .max(98.0, 'Target must be at most 98.00')
    .refine(
      (val) =>
        Number.isFinite(val) &&
        Math.abs(val * 100 - Math.round(val * 100)) < 1e-6,
      'Max 2 decimal places allowed'
    ),
});
```
On submit, `onSubmit` / `onDeal` also checks `Number(values.betAmount) > Number(balance)` against the Zustand store so over-balance bets are caught immediately with a toast.

### Dynamic Step Buttons (`getDynamicBetStep`)
Defined in [utils.js](file:///Users/charancherry/dev/ccWorkSpace/Casino/casino-frontend/src/lib/utils.js), the `-step` / `+step` buttons scale automatically with the current bet size:
- `1 – 400` $\rightarrow$ `50`
- `401 – 900` $\rightarrow$ `100`
- `901 – 4999` $\rightarrow$ `500`
- `5000+` $\rightarrow$ `1000`

Combined with Quick Chips (`100`, `500`, `1K`, `5K`), `1/2`, `2x`, and `MAX` (clamped to `Math.floor(Number(balance))`), players can adjust bets rapidly without typing.

### Provably Fair & Stats Pages
- [FairnessPage.jsx](file:///Users/charancherry/dev/ccWorkSpace/Casino/casino-frontend/src/pages/FairnessPage.jsx): Reads URL query params (`?type=DICE&serverSeedHash=...&clientSeed=...&nonce=...`) so clicking `Verify #nonce` from Dice or Blackjack pre-fills the verifier. Persists the most recently rotated `revealedSeed` in `sessionStorage` (`casino_last_revealed_seed`) and renders the verified 52-card Blackjack deck using `<PlayingCard compact />`.
- [StatsPage.jsx](file:///Users/charancherry/dev/ccWorkSpace/Casino/casino-frontend/src/pages/StatsPage.jsx): Displays 6 KPI cards (`Net Profit`, `Total Wagered`, `Total Payout`, `Total Bets`, `Total Wins`, `Win Rate`), a per-game breakdown table, and tabbed **Leaderboard** (`NET_PROFIT` vs `WAGERED`, highlighting the current `accountId` row with a `You` badge) and paginated **Audit Trail**.

---

## 7. Framer Motion Animations (`Dice3D`, `ResultFeedback`) & SVG Card Deck

### CSS 3D Cube in Framer Motion ([Dice3D.jsx](file:///Users/charancherry/dev/ccWorkSpace/Casino/casino-frontend/src/components/Dice3D.jsx))
A 3D die is built from 6 flat `<div>` faces (`CubeFace`) inside a parent with `perspective: '700px'` and `transformStyle: 'preserve-3d'`. Each face is `112px × 112px` (`h-28 w-28`), so pushing each face outward by half its width (`56px`) forms a watertight cube:
- Face 1 (Front): `rotateY(0deg) translateZ(56px)`
- Face 2 (Right): `rotateY(90deg) translateZ(56px)`
- Face 3 (Top): `rotateX(90deg) translateZ(56px)`
- Face 4 (Bottom): `rotateX(-90deg) translateZ(56px)`
- Face 5 (Left): `rotateY(-90deg) translateZ(56px)`
- Face 6 (Back): `rotateY(180deg) translateZ(56px)`

`getDiceFace(rollResult)` maps `0.00–99.99` to faces `1..6` via `Math.min(6, Math.max(1, Math.ceil((Number(rollResult) / 100) * 6)))`. Each roll increments `rollCount`, adding `rollCount * 720` degrees so the cube always tumbles forward smoothly to `FACE_ROTATIONS[face]`.

### Win Confetti & Loss Shake ([ResultFeedback.jsx](file:///Users/charancherry/dev/ccWorkSpace/Casino/casino-frontend/src/components/ResultFeedback.jsx))
- **Win:** Renders 28 pre-computed confetti `motion.span` particles shooting from `left: '8%'` and `'92%'` plus `🎉`/`🎊` poppers.
- **Loss:** Renders a full-screen crimson inset `boxShadow` vignette pulse (`rgba(192, 57, 43, 0.75)`) while `DicePage` / `BlackjackPage` animates a horizontal shake (`x: [0, -10, 10, -8, 8, -4, 4, 0]`).

### SVG Card Deck: From French `R/D/V` to English Illustrated `K/Q/J` ([Card.jsx](file:///Users/charancherry/dev/ccWorkSpace/Casino/casino-frontend/src/components/Card.jsx))
Our initial open-source SVG playing card pack used French corner indices (`R` for *Roi*/King, `D` for *Dame*/Queen, `V` for *Valet*/Jack). Players expecting English `K/Q/J` found this confusing, so we replaced all 52 face cards and `back.svg` in `casino-frontend/public/cards/` with an English illustrated deck (`ace-spades.svg`, `king-hearts.svg`, etc.). `getCardImageSrc(card)` maps `{ rank, suit }` to `/cards/${card.rank.toLowerCase()}-${card.suit.toLowerCase()}.svg` (or `/cards/back.svg` when `hidden` or `code === '??'`).

---

## 8. Web Audio API Sound Engine & Browser Autoplay Policy (`sound.js`)

[sound.js](file:///Users/charancherry/dev/ccWorkSpace/Casino/casino-frontend/src/lib/sound.js) manages both background music (BGM) and sound effects (SFX):
1. **BGM Loop (`BGM_NORMAL_VOLUME = 0.30`):** Plays `/sounds/bg-music.mp3` with `loop = true`. If the MP3 fails to load (e.g., missing file), an `error` listener automatically falls back to `startSynthBgmLoop()`, which synthesizes a warm jazz-lounge chord progression (`Dm9 -> G13 -> Cmaj9 -> A7alt`) using Web Audio `OscillatorNode`s.
2. **Audio Ducking (`BGM_DUCKED_VOLUME = 0.06`):** When `playSound('win')` or `playSound('lose')` fires, `duckBackgroundMusic(1500)` drops BGM volume from `0.30` down to `0.06` for `1500ms` so the win chime or loss cue cuts through cleanly, then restores `0.30`.
3. **Browser Autoplay Policy Unlock ([App.jsx](file:///Users/charancherry/dev/ccWorkSpace/Casino/casino-frontend/src/App.jsx)):** Modern browsers block `audio.play()` on page load before a user gesture. `App.jsx` calls `startBackgroundMusic()` on mount *and* registers a `{ once: true, passive: true }` listener on `['pointerdown', 'keydown', 'touchstart', 'click', 'scroll']` so the first tap or keypress unlocks audio seamlessly.
4. **Synthesized SFX Fallback:** `playSynthFallback(name)` generates distinct tones for `bet-up` (1400→2200 Hz sine), `bet-down` (1600→950 Hz sine), `win` (C5-E5-G5-C6 triangle arpeggio), `lose` (sawtooth drop), `deal`, `chip-put`, and `dice-roll`.

---

## 9. Real-World Frontend Bugs We Hit & Solved

Every one of these bugs happened in real development on this codebase—and knowing them is gold for exhibition Q&A:

1. **`create-vite` Interactive Hang:** Running `npm create vite@latest` without non-interactive flags stalled in automation waiting for framework/variant prompts. Always scaffold non-interactively or pass explicit template flags.
2. **Blank Green Screen (`ReferenceError: global is not defined`):** `sockjs-client` referenced Node's `global` object in the browser bundle, crashing React before mount and leaving only the `<body class="bg-felt-dark">` green background. Fixed by adding `define: { global: 'globalThis' }` in [vite.config.js](file:///Users/charancherry/dev/ccWorkSpace/Casino/casino-frontend/vite.config.js) (commit `ab18a01`).
3. **Initial `401` Toast Race:** On first visit (no session cookie), `<Routes>` mounted immediately while `bootstrapSession()` was still running. `DicePage`, `FairnessPage`, and `StatsPage` fired API requests before `POST /api/sessions` completed, triggering `401` error toasts! Fixed by gating `<Routes>` behind `isBootstrapping` in [App.jsx](file:///Users/charancherry/dev/ccWorkSpace/Casino/casino-frontend/src/App.jsx) (commit `ab18a01`).
4. **Infinite-Spinning 3D Dice (`repeat: Infinity`):** In `Dice3D.jsx`, the rolling transition originally used `{ duration: 0.7, ease: 'linear', repeat: Infinity }`. When `isRolling` flipped to `false`, Framer Motion could get stuck in the infinite loop instead of settling onto the target face. Fixed by removing `repeat: Infinity` and accumulating `rollCount * 720` degrees (commit `c0f60a0`).
5. **Loss-Key React Remount Bug (Dice Respinning & Cards Re-Dealing on Loss):** We initially put `key={`dice-card-${feedback.status === 'loss' ? feedback.key : 'idle'}`}` on the outer `motion.div` in `DicePage.jsx` (and `bj-table-...` in `BlackjackPage.jsx`) to re-trigger the shake animation. Changing a React `key` **destroys and remounts the entire subtree**—causing `Dice3D` to reset to `initial={{ rotateX: 0, rotateY: 180 }}` and re-spin, and causing every `<Card />` in Blackjack to replay its deal entrance animation! Fixed by removing the dynamic `key` prop so `motion.div` animates `x` in-place without unmounting children (commit `bffc2be`).
6. **Mobile Bet Input Squeeze (Milestone 7):** Putting 6 items (`[-step] [Input] [+step] [1/2] [2x] [MAX]`) in one horizontal flex row compresses `<Input>` to ~30px on a 375px phone screen. [milestone-7-mobile-ux.md](file:///Users/charancherry/dev/ccWorkSpace/Casino/milestones/milestone-7-mobile-ux.md) documents the two-row mobile layout fix (`flex-col sm:flex-row`, full-width `text-base` input on row 1, `grid-cols-5` buttons on row 2).

---

## 10. Build-It-Alone Blueprint (Zero to Production Bundle)

Follow these steps to rebuild the CasinoCore frontend from scratch:
1. **Scaffold & Install:** Initialize Vite + React (`npm create vite@latest casino-frontend -- --template react`), then install `react-router`, `zustand`, `axios`, `react-hook-form`, `@hookform/resolvers`, `zod`, `framer-motion`, `@stomp/stompjs`, `sockjs-client`, `sonner`, `lucide-react`, `clsx`, `tailwind-merge`, `radix-ui`, and `@tailwindcss/vite`.
2. **Configure Vite (`vite.config.js`):** Add `react()` + `tailwindcss()` plugins, `define: { global: 'globalThis' }`, `@` $\rightarrow$ `./src` alias, and `/api` + `/ws` (`ws: true`) dev proxies.
3. **Theme & Layout (`src/index.css`, `index.html`, `Layout.jsx`):** Set `<html class="dark">`, define `@theme` colors (`--color-felt`, `--color-gold`, etc.) and fonts, add `.casino-bg` + `.casino-vignette`, and install `shadcn/ui` primitives into `src/components/ui/`.
4. **Core Infrastructure (`api.js`, `useCasinoStore.js`, `sound.js`):** Create the Axios client (`withCredentials: true`, `Idempotency-Key`, `extractApiError`), Zustand `bootstrapSession()` (`GET /wallet/balance` $\rightarrow$ `401` $\rightarrow$ `POST /sessions`), and Web Audio BGM + ducking SFX engine.
5. **Gate Routes in `App.jsx`:** Call `bootstrapSession()` on mount, attach autoplay-unlock listeners for BGM, and render `<Routes>` only after `isBootstrapping` is `false`.
6. **Build Pages & Animations:** Implement `useBlackjackSocket.js`, `Dice3D.jsx`, `Card.jsx`, `ResultFeedback.jsx`, and the 4 pages (`DicePage`, `BlackjackPage`, `FairnessPage`, `StatsPage`).
7. **Build for Production:** Run `npm run build` to output the static bundle in `casino-frontend/dist/` ready for Nginx.

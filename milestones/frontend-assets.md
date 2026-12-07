# CasinoCore Frontend: Assets, Design Tokens & Dependencies Spec

## 1. Playing Cards (Blackjack)
- **Source:** `github.com/jackyroben/playing-cards-png-svg` (CC BY 4.0)
- **Target Directory:** `casino-frontend/src/assets/cards/`
- **Naming Convention:** `{rank}-{suit}.svg` (e.g., `ace-spades.svg`, `king-hearts.svg`, `ten-diamonds.svg`, `jack-clubs.svg`, `queen-diamonds.svg`, `two-clubs.svg`, ..., `back.svg`).
- **Backend `CardView` Mapping:**
  - `CardView { rank: "ACE", suit: "SPADES" }` $\rightarrow$ `ace-spades.svg`
  - `CardView { rank: "TEN", suit: "HEARTS" }` $\rightarrow$ `ten-hearts.svg`
  - `CardView { hidden: true }` $\rightarrow$ `back.svg`
- **Suit Colors (Score Badges):**
  - `HEARTS`, `DIAMONDS` $\rightarrow$ `text-red-500`
  - `CLUBS`, `SPADES` $\rightarrow$ `text-gray-900`

---

## 2. Dice
- **Source:** `onnoff.itch.io/cards-plus-dice` (CC BY 4.0)
- **Target Directory:** `casino-frontend/src/assets/dice/`
- **Files:** `dice-1.png` through `dice-6.png`
- **Animation & Mapping (`Dice3D.jsx`):**
  - CSS 3D cube (6 faces) or rapid face-cycle animated with **Framer Motion** (`rotateX` + `rotateY` spin for `1.5s`).
  - Settle face mapped from backend `rollResult` (`0.00–99.99`): `Math.max(1, Math.min(6, Math.ceil((rollResult / 100) * 6)))`.

---

## 3. Casino Chips
- **Source:** `onnoff.itch.io/cards-plus-dice` (CC BY 4.0)
- **Target Directory:** `casino-frontend/src/assets/chips/`
- **Files:** `chip-100.png`, `chip-500.png`, `chip-1000.png`, `chip-5000.png`, `chip-10000.png`
- **Usage:** Decorative/quick-bet chips next to bet input, chip clink sound on bet, and `24x24` history row icons.

---

## 4. Table Felt Background
- **Source:** `texturecan.com/tag/Casino/` or Freepik (`512x512` seamless green felt tile)
- **Target File:** `casino-frontend/src/assets/textures/felt-green-512.jpg` (or `/textures/felt-green-512.jpg` in `public/` if referenced via CSS URL)
- **CSS Classes:**
  ```css
  .casino-bg {
    background-image: url('/textures/felt-green-512.jpg');
    background-repeat: repeat;
    background-size: 512px 512px;
  }
  .casino-vignette {
    background: radial-gradient(ellipse at center, transparent 30%, rgba(0,0,0,0.7) 100%);
  }
  ```

---

## 5. Sound Effects
- **Source:** `freesound.org` (CC0) or `kenney.nl/assets` ("Casino Audio" pack)
- **Target Directory:** `casino-frontend/src/assets/sounds/`
- **Files:** `dice-roll.mp3`, `card-shuffle.mp3`, `chip-put.mp3`
- **Behavior:** Muted by default, header mute/unmute toggle, volume `0.3`.

---

## 6. Typography & Color Tokens (`index.html` + `src/index.css`)
- **Google Fonts (`index.html` `<head>`):**
  ```html
  <link href="https://fonts.googleapis.com/css2?family=Playfair+Display:wght@400;700&family=Inter:wght@400;500;600&family=JetBrains+Mono:wght@400&display=swap" rel="stylesheet" />
  ```
- **Tailwind v4 `@theme` (`src/index.css`):**
  ```css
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

---

## 7. NPM Dependencies (`casino-frontend/package.json`)
- **Dependencies:** `react@^19`, `react-dom@^19`, `react-router@^7`, `zustand@^5`, `axios@^1.7`, `@stomp/stompjs@^7`, `sockjs-client@^1.6`, `framer-motion@^12`, `react-hook-form@^7.50`, `zod@^3.23`, `@hookform/resolvers@^3.9`, `lucide-react@^0.400`, `sonner@^1.5`, `clsx@^2.1`, `tailwind-merge@^2.5`, `class-variance-authority@^0.7`
- **DevDependencies:** `vite@^6`, `@vitejs/plugin-react@^4.3`, `tailwindcss@^4`, `@tailwindcss/vite@^4`, `shadcn@^2` (`new-york` style; components: `button card input slider table badge toast tabs dialog`)

---

## 8. Final Asset Tree (`casino-frontend/src/assets/`)
```text
src/assets/
├── cards/      (52 {rank}-{suit}.svg + back.svg)
├── dice/       (dice-1.png .. dice-6.png)
├── chips/      (chip-100.png .. chip-10000.png)
├── textures/   (felt-green-512.jpg)
└── sounds/     (dice-roll.mp3, card-shuffle.mp3, chip-put.mp3)
```

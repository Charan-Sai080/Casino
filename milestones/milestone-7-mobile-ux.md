# Milestone 7: Mobile-First UX & Responsive Polish (Future Plan)

**Goal:** Make every screen on `https://cherrys-casino.work.gd` crisp, readable, and thumb-friendly on mobile phones (`360px`–`430px` viewports) without squeezing inputs or overflowing tables.

---

## Identified Mobile Bug (Observed on Phone)
- **Bet Amount Input Squeezed to 1 Digit:** In `DicePage.jsx` and `BlackjackPage.jsx`, the bet row currently places 6 items in one horizontal flex row (`[-step] [Input] [+step] [1/2] [2x] [MAX]`). On a ~375px phone screen, the 5 buttons compress `<Input>` down to ~30px so only 1 digit is visible.

---

## Divided Tasks

### M7.1 — Two-Row Mobile Bet Control (`DicePage.jsx`, `BlackjackPage.jsx`, `WalletDialog.jsx`)
- **Layout:** Stack the bet control on mobile (`flex-col gap-2 sm:flex-row sm:items-center`):
  - **Row 1 (Mobile):** Full-width `<Input>` (`w-full text-base` — `16px` font prevents iOS Safari auto-zoom on input focus).
  - **Row 2 (Mobile):** `grid grid-cols-5 gap-1.5` for `[-step]`, `[+step]`, `[1/2]`, `[2x]`, `[MAX]` with comfortable tap targets (`h-9`).
  - **Desktop (`sm:`+):** Keep compact single-row or clean 2-row layout with `min-w-[120px]` on `<Input>`.

### M7.2 — Mobile Header, Blackjack Action Grid & Tables
- **`Header.jsx`:** Make navigation + balance pill + `+ Wallet` + mute button wrap cleanly or use a compact mobile nav row below the brand bar on `< 640px` so nothing clips off-screen.
- **`BlackjackPage.jsx`:**
  - Use a clean `grid-cols-2 sm:flex` layout for action buttons (`HIT`, `STAND`, `DOUBLE DOWN`, `SPLIT`, `SURRENDER`) with `min-h-[44px]` touch targets.
  - Ensure `Card` (`compact` on mobile) fits 4–5 cards per row without horizontal page overflow, including Split Hand 1 & Hand 2.
- **History / Stats / Audit Tables (`DicePage`, `BlackjackPage`, `StatsPage`):**
  - Wrap tables in `overflow-x-auto` and hide low-priority columns (`hidden md:table-cell`) on phones so key columns (Outcome, Bet, Payout) stay legible.

### M7.3 — Mobile Viewport & Live Verification
- Test all 4 routes (`/dice`, `/blackjack`, `/fairness`, `/stats`) at `375×812` and `390×844` viewports.
- Push to `main` and let GitHub Actions CI/CD deploy automatically to `https://cherrys-casino.work.gd`.

# CasinoCore Frontend Assets Inventory & Replacement Guide

All required visual and audio assets are currently staged in `casino-frontend/public/` so the application builds and renders cleanly with zero 404s.

## Staged Assets

| Category | Directory / File | Source / Status |
| :--- | :--- | :--- |
| **Playing Cards** | `public/cards/{rank}-{suit}.svg` (52) + `back.svg` | Downloaded from `https://github.com/jackyroben/playing-cards-png-svg` (`classic-french-playing-cards-svg.zip`, CC BY 4.0) |
| **Table Felt** | `public/textures/felt-green-512.jpg` | Procedurally generated 512x512 seamless `#1a5c38` felt tile |
| **Dice Faces** | `public/dice/dice-1.png` .. `dice-6.png` | Procedurally generated 128x128 transparent PNGs |
| **Casino Chips** | `public/chips/chip-100.png` .. `chip-10000.png` | Procedurally generated 128x128 transparent PNGs |
| **Sound Effects** | `public/sounds/dice-roll.mp3`, `card-shuffle.mp3`, `chip-put.mp3` | Synthesized MP3 placeholders |

## Optional Manual Replacements

If you want to swap in studio-authored packs later, drop files into the same paths under `casino-frontend/public/`:

- **Dice & Chips (CC BY 4.0):** `https://onnoff.itch.io/cards-plus-dice`
  - Replace `public/dice/dice-1.png` .. `public/dice/dice-6.png`
  - Replace `public/chips/chip-100.png`, `chip-500.png`, `chip-1000.png`, `chip-5000.png`, `chip-10000.png`
- **Seamless Table Felt (CC0):** `https://texturecan.com/tag/Casino/`
  - Replace `public/textures/felt-green-512.jpg`
- **Casino Audio (CC0):** `https://kenney.nl/assets/casino-audio` or `https://freesound.org`
  - Replace `public/sounds/dice-roll.mp3`, `card-shuffle.mp3`, `chip-put.mp3`

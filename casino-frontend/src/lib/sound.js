const SOUND_FILES = {
  'dice-roll': '/sounds/dice-roll.mp3',
  'card-shuffle': '/sounds/card-shuffle.mp3',
  'chip-put': '/sounds/chip-put.mp3',
};

const DEFAULT_VOLUME = 0.3;

let isMuted = true;
let audioCtx = null;
const audioCache = new Map();

function getAudioContext() {
  if (typeof window === 'undefined') return null;
  if (!audioCtx) {
    const Ctx = window.AudioContext || window.webkitAudioContext;
    if (Ctx) {
      audioCtx = new Ctx();
    }
  }
  return audioCtx;
}

/**
 * Web Audio API synthesized fallback when an MP3 asset cannot be loaded or decoded.
 */
function playSynthFallback(name) {
  try {
    const ctx = getAudioContext();
    if (!ctx) return;
    if (ctx.state === 'suspended') {
      ctx.resume().catch(() => {});
    }

    const now = ctx.currentTime;
    const gain = ctx.createGain();
    gain.gain.setValueAtTime(DEFAULT_VOLUME * 0.4, now);
    gain.connect(ctx.destination);

    if (name === 'chip-put') {
      const osc = ctx.createOscillator();
      osc.type = 'sine';
      osc.frequency.setValueAtTime(2400, now);
      osc.frequency.exponentialRampToValueAtTime(1600, now + 0.08);
      gain.gain.exponentialRampToValueAtTime(0.001, now + 0.09);
      osc.connect(gain);
      osc.start(now);
      osc.stop(now + 0.09);
    } else if (name === 'card-shuffle') {
      const osc = ctx.createOscillator();
      osc.type = 'triangle';
      osc.frequency.setValueAtTime(320, now);
      osc.frequency.exponentialRampToValueAtTime(140, now + 0.12);
      gain.gain.exponentialRampToValueAtTime(0.001, now + 0.14);
      osc.connect(gain);
      osc.start(now);
      osc.stop(now + 0.14);
    } else if (name === 'dice-roll') {
      [0, 0.08, 0.17].forEach((offset, idx) => {
        const osc = ctx.createOscillator();
        const clickGain = ctx.createGain();
        osc.type = 'square';
        osc.frequency.setValueAtTime(700 + idx * 110, now + offset);
        clickGain.gain.setValueAtTime(DEFAULT_VOLUME * 0.25, now + offset);
        clickGain.gain.exponentialRampToValueAtTime(0.001, now + offset + 0.04);
        osc.connect(clickGain);
        clickGain.connect(ctx.destination);
        osc.start(now + offset);
        osc.stop(now + offset + 0.04);
      });
    }
  } catch {
    // Ignore audio context errors in restricted environments.
  }
}

export function getMuted() {
  return isMuted;
}

export function setMuted(muted) {
  isMuted = Boolean(muted);
}

export function toggleMuted() {
  isMuted = !isMuted;
  return isMuted;
}

/**
 * Play a named casino sound effect ('dice-roll' | 'card-shuffle' | 'chip-put').
 * Muted by default; safely no-ops if muted or blocked by browser autoplay policy.
 */
export function playSound(name, options = {}) {
  const muted = options.muted !== undefined ? options.muted : isMuted;
  if (muted) return;

  const src = SOUND_FILES[name];
  if (!src || typeof Audio === 'undefined') {
    playSynthFallback(name);
    return;
  }

  try {
    let base = audioCache.get(name);
    if (!base) {
      base = new Audio(src);
      base.preload = 'auto';
      audioCache.set(name, base);
    }

    const instance = base.cloneNode();
    instance.volume = DEFAULT_VOLUME;

    const playPromise = instance.play();
    if (playPromise && typeof playPromise.catch === 'function') {
      playPromise.catch((err) => {
        // Fallback only if media failed to load; autoplay blocks are safely ignored.
        if (err && err.name !== 'NotAllowedError') {
          playSynthFallback(name);
        }
      });
    }
  } catch {
    playSynthFallback(name);
  }
}

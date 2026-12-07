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
 * Web Audio API synthesized sound generator for distinct casino feedback
 * (deal/shuffle, win, lose, bet-up, bet-down, dice-roll, chip-put).
 */
function playSynthFallback(name) {
  try {
    const ctx = getAudioContext();
    if (!ctx) return;
    if (ctx.state === 'suspended') {
      ctx.resume().catch(() => {});
    }

    const now = ctx.currentTime;

    if (name === 'bet-up') {
      // Crisp ascending chip clink when increasing bet
      const osc = ctx.createOscillator();
      const gain = ctx.createGain();
      osc.type = 'sine';
      osc.frequency.setValueAtTime(1400, now);
      osc.frequency.exponentialRampToValueAtTime(2200, now + 0.06);
      gain.gain.setValueAtTime(DEFAULT_VOLUME * 0.35, now);
      gain.gain.exponentialRampToValueAtTime(0.001, now + 0.07);
      osc.connect(gain);
      gain.connect(ctx.destination);
      osc.start(now);
      osc.stop(now + 0.07);
    } else if (name === 'bet-down') {
      // Crisp descending chip clink when decreasing bet
      const osc = ctx.createOscillator();
      const gain = ctx.createGain();
      osc.type = 'sine';
      osc.frequency.setValueAtTime(1600, now);
      osc.frequency.exponentialRampToValueAtTime(950, now + 0.07);
      gain.gain.setValueAtTime(DEFAULT_VOLUME * 0.35, now);
      gain.gain.exponentialRampToValueAtTime(0.001, now + 0.08);
      osc.connect(gain);
      gain.connect(ctx.destination);
      osc.start(now);
      osc.stop(now + 0.08);
    } else if (name === 'win') {
      // Bright ascending C-E-G-C arpeggio chime
      [523.25, 659.25, 783.99, 1046.5].forEach((freq, idx) => {
        const osc = ctx.createOscillator();
        const noteGain = ctx.createGain();
        const start = now + idx * 0.07;
        osc.type = 'triangle';
        osc.frequency.setValueAtTime(freq, start);
        noteGain.gain.setValueAtTime(DEFAULT_VOLUME * 0.45, start);
        noteGain.gain.exponentialRampToValueAtTime(0.001, start + 0.22);
        osc.connect(noteGain);
        noteGain.connect(ctx.destination);
        osc.start(start);
        osc.stop(start + 0.23);
      });
    } else if (name === 'lose') {
      // Subtle descending two-note low tone
      [311.13, 220.0].forEach((freq, idx) => {
        const osc = ctx.createOscillator();
        const noteGain = ctx.createGain();
        const start = now + idx * 0.11;
        osc.type = 'sawtooth';
        osc.frequency.setValueAtTime(freq, start);
        noteGain.gain.setValueAtTime(DEFAULT_VOLUME * 0.22, start);
        noteGain.gain.exponentialRampToValueAtTime(0.001, start + 0.18);
        osc.connect(noteGain);
        noteGain.connect(ctx.destination);
        osc.start(start);
        osc.stop(start + 0.19);
      });
    } else if (name === 'deal' || name === 'card-shuffle') {
      // Rapid card-snap flicks for card distribution
      [0, 0.06, 0.12].forEach((offset) => {
        const osc = ctx.createOscillator();
        const snapGain = ctx.createGain();
        osc.type = 'triangle';
        osc.frequency.setValueAtTime(420, now + offset);
        osc.frequency.exponentialRampToValueAtTime(160, now + offset + 0.045);
        snapGain.gain.setValueAtTime(DEFAULT_VOLUME * 0.35, now + offset);
        snapGain.gain.exponentialRampToValueAtTime(0.001, now + offset + 0.05);
        osc.connect(snapGain);
        snapGain.connect(ctx.destination);
        osc.start(now + offset);
        osc.stop(now + offset + 0.055);
      });
    } else if (name === 'chip-put') {
      const osc = ctx.createOscillator();
      const gain = ctx.createGain();
      osc.type = 'sine';
      osc.frequency.setValueAtTime(2400, now);
      osc.frequency.exponentialRampToValueAtTime(1600, now + 0.08);
      gain.gain.setValueAtTime(DEFAULT_VOLUME * 0.4, now);
      gain.gain.exponentialRampToValueAtTime(0.001, now + 0.09);
      osc.connect(gain);
      gain.connect(ctx.destination);
      osc.start(now);
      osc.stop(now + 0.09);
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
 * Play a named casino sound effect:
 * 'dice-roll' | 'card-shuffle' | 'deal' | 'chip-put' | 'bet-up' | 'bet-down' | 'win' | 'lose'.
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
    let audio = audioCache.get(src);
    if (!audio) {
      audio = new Audio(src);
      audio.volume = DEFAULT_VOLUME;
      audioCache.set(src, audio);
    }
    audio.currentTime = 0;
    audio.volume = DEFAULT_VOLUME;
    const playPromise = audio.play();
    if (playPromise && typeof playPromise.catch === 'function') {
      playPromise.catch((err) => {
        if (err && err.name === 'NotAllowedError') {
          return;
        }
        playSynthFallback(name);
      });
    }
  } catch {
    playSynthFallback(name);
  }
}

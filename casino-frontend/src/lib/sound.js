const SOUND_FILES = {
  'dice-roll': '/sounds/dice-roll.mp3',
  'card-shuffle': '/sounds/card-shuffle.mp3',
  'chip-put': '/sounds/chip-put.mp3',
};

const BGM_SRC = '/sounds/bg-music.mp3';
const DEFAULT_VOLUME = 0.3;
const BGM_NORMAL_VOLUME = 0.30;
const BGM_DUCKED_VOLUME = 0.06;

// Unmuted by default per user preference
let isMuted = false;
let audioCtx = null;
const audioCache = new Map();

let bgmAudio = null;
let bgmFailed = false;
let duckTimer = null;
let synthBgmTimer = null;
let synthBgmMasterGain = null;
let isBgmRunning = false;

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

function getTargetBgmVolume(ducked = false) {
  if (isMuted) return 0;
  return ducked ? BGM_DUCKED_VOLUME : BGM_NORMAL_VOLUME;
}

/**
 * Dampens (ducks) background music briefly while win/lose cues play.
 */
export function duckBackgroundMusic(durationMs = 1500) {
  if (isMuted) return;
  if (bgmAudio) {
    bgmAudio.volume = BGM_DUCKED_VOLUME;
  }
  if (synthBgmMasterGain && audioCtx) {
    synthBgmMasterGain.gain.setTargetAtTime(BGM_DUCKED_VOLUME * 0.45, audioCtx.currentTime, 0.06);
  }
  if (duckTimer) clearTimeout(duckTimer);
  duckTimer = setTimeout(() => {
    if (bgmAudio && !isMuted) {
      bgmAudio.volume = BGM_NORMAL_VOLUME;
    }
    if (synthBgmMasterGain && audioCtx && !isMuted) {
      synthBgmMasterGain.gain.setTargetAtTime(BGM_NORMAL_VOLUME * 0.45, audioCtx.currentTime, 0.25);
    }
  }, durationMs);
}

/**
 * Subtle Web Audio warm jazz-lounge chord fallback (Dm9 -> G13 -> Cmaj9 -> A7)
 * used only if /sounds/bg-music.mp3 is not present.
 */
function startSynthBgmLoop() {
  if (synthBgmTimer || typeof window === 'undefined') return;
  const ctx = getAudioContext();
  if (!ctx) return;

  if (!synthBgmMasterGain) {
    synthBgmMasterGain = ctx.createGain();
    synthBgmMasterGain.gain.setValueAtTime(getTargetBgmVolume(false) * 0.45, ctx.currentTime);
    synthBgmMasterGain.connect(ctx.destination);
  }

  const chords = [
    [293.66, 349.23, 440.0, 523.25, 659.25], // Dm9
    [196.0, 329.63, 392.0, 493.88, 587.33],  // G13
    [261.63, 329.63, 392.0, 493.88, 587.33], // Cmaj9
    [220.0, 277.18, 349.23, 392.0, 523.25],  // A7alt
  ];
  let step = 0;

  const playBar = () => {
    if (isMuted || !isBgmRunning) return;
    if (ctx.state === 'suspended') {
      ctx.resume().catch(() => {});
    }
    const now = ctx.currentTime;
    const notes = chords[step % chords.length];
    step += 1;

    notes.forEach((freq) => {
      const osc = ctx.createOscillator();
      const noteGain = ctx.createGain();
      osc.type = 'sine';
      osc.frequency.setValueAtTime(freq, now);
      noteGain.gain.setValueAtTime(0.0001, now);
      noteGain.gain.linearRampToValueAtTime(0.14, now + 0.35);
      noteGain.gain.exponentialRampToValueAtTime(0.001, now + 2.8);
      osc.connect(noteGain);
      noteGain.connect(synthBgmMasterGain);
      osc.start(now);
      osc.stop(now + 2.85);
    });
  };

  playBar();
  synthBgmTimer = setInterval(playBar, 2900);
}

function stopSynthBgmLoop() {
  if (synthBgmTimer) {
    clearInterval(synthBgmTimer);
    synthBgmTimer = null;
  }
}

export function startBackgroundMusic() {
  if (typeof window === 'undefined' || isMuted) return;
  isBgmRunning = true;

  if (!bgmFailed && typeof Audio !== 'undefined') {
    if (!bgmAudio) {
      bgmAudio = new Audio(BGM_SRC);
      bgmAudio.loop = true;
      bgmAudio.volume = BGM_NORMAL_VOLUME;
      bgmAudio.addEventListener('error', () => {
        bgmFailed = true;
        bgmAudio = null;
        if (!isMuted && isBgmRunning) {
          startSynthBgmLoop();
        }
      });
    }
    bgmAudio.volume = BGM_NORMAL_VOLUME;
    const promise = bgmAudio.play();
    if (promise && typeof promise.catch === 'function') {
      promise.catch(() => {
        // Autoplay blocked until first user gesture; App.jsx retries on pointerdown/keydown
      });
    }
    return;
  }

  startSynthBgmLoop();
}

export function pauseBackgroundMusic() {
  isBgmRunning = false;
  if (bgmAudio) {
    bgmAudio.pause();
  }
  stopSynthBgmLoop();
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
  if (isMuted) {
    pauseBackgroundMusic();
  } else {
    startBackgroundMusic();
  }
}

export function toggleMuted() {
  setMuted(!isMuted);
  return isMuted;
}

/**
 * Play a named casino sound effect:
 * 'dice-roll' | 'card-shuffle' | 'deal' | 'chip-put' | 'bet-up' | 'bet-down' | 'win' | 'lose'.
 * Unmuted by default; dampens background music on win/lose.
 */
export function playSound(name, options = {}) {
  const muted = options.muted !== undefined ? options.muted : isMuted;
  if (muted) return;

  if (name === 'win' || name === 'lose') {
    duckBackgroundMusic(1500);
  }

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

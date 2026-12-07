import { useEffect, useRef } from 'react';
import { motion } from 'framer-motion';
import { Badge } from '@/components/ui/badge';

const FACE_IMAGES = {
  1: '/dice/dice-1.png',
  2: '/dice/dice-2.png',
  3: '/dice/dice-3.png',
  4: '/dice/dice-4.png',
  5: '/dice/dice-5.png',
  6: '/dice/dice-6.png',
};

// Target cube rotations (in degrees) to bring each face to the front
const FACE_ROTATIONS = {
  1: { x: 0, y: 0 },
  2: { x: 0, y: -90 },
  3: { x: -90, y: 0 },
  4: { x: 90, y: 0 },
  5: { x: 0, y: 90 },
  6: { x: 0, y: 180 },
};

/**
 * Maps a 0.00–99.99 rollResult to die face 1..6.
 * Defaults to face 6 before the first roll.
 */
export function getDiceFace(rollResult) {
  if (rollResult === null || rollResult === undefined || Number.isNaN(Number(rollResult))) {
    return 6;
  }
  return Math.min(6, Math.max(1, Math.ceil((Number(rollResult) / 100) * 6)));
}

export default function Dice3D({
  rollResult = null,
  won = null,
  isRolling = false,
  rollCount = 0,
}) {
  const face = getDiceFace(rollResult);
  const targetRotation = FACE_ROTATIONS[face];
  const prevSpinRef = useRef({ x: 0, y: 180 });

  // Accumulate 720deg spins per roll so the cube always tumbles forward smoothly
  const spinTurns = rollCount * 720;
  const animateX = isRolling
    ? prevSpinRef.current.x + 540
    : spinTurns + targetRotation.x;
  const animateY = isRolling
    ? prevSpinRef.current.y + 720
    : spinTurns + targetRotation.y;

  useEffect(() => {
    if (!isRolling) {
      prevSpinRef.current = {
        x: spinTurns + targetRotation.x,
        y: spinTurns + targetRotation.y,
      };
    }
  }, [isRolling, spinTurns, targetRotation.x, targetRotation.y]);

  const hasResult = rollResult !== null && rollResult !== undefined && !isRolling;

  return (
    <div className="flex flex-col items-center justify-center gap-5 py-4">
      <div
        className="relative flex h-36 w-36 items-center justify-center"
        style={{ perspective: '700px' }}
      >
        {/* Subtle table glow behind the cube */}
        <div
          className={`pointer-events-none absolute inset-2 rounded-full blur-xl transition-colors duration-500 ${
            isRolling
              ? 'bg-gold/25'
              : hasResult && won === true
                ? 'bg-win/35'
                : hasResult && won === false
                  ? 'bg-lose/30'
                  : 'bg-gold/15'
          }`}
        />

        <motion.div
          className="relative h-28 w-28"
          style={{ transformStyle: 'preserve-3d' }}
          initial={{ rotateX: 0, rotateY: 180 }}
          animate={{ rotateX: animateX, rotateY: animateY }}
          transition={
            isRolling
              ? { duration: 0.7, ease: 'linear', repeat: Infinity }
              : { duration: 1.5, ease: [0.22, 1, 0.36, 1] }
          }
        >
          {/* Face 1 - Front */}
          <CubeFace face={1} transform="rotateY(0deg) translateZ(56px)" />
          {/* Face 2 - Right */}
          <CubeFace face={2} transform="rotateY(90deg) translateZ(56px)" />
          {/* Face 3 - Top */}
          <CubeFace face={3} transform="rotateX(90deg) translateZ(56px)" />
          {/* Face 4 - Bottom */}
          <CubeFace face={4} transform="rotateX(-90deg) translateZ(56px)" />
          {/* Face 5 - Left */}
          <CubeFace face={5} transform="rotateY(-90deg) translateZ(56px)" />
          {/* Face 6 - Back */}
          <CubeFace face={6} transform="rotateY(180deg) translateZ(56px)" />
        </motion.div>
      </div>

      {/* Numeric Roll Result & Outcome Badge */}
      <div className="flex flex-col items-center gap-2 text-center">
        {isRolling ? (
          <div className="flex items-center gap-2">
            <span className="font-mono text-3xl font-semibold tracking-wider text-gold-light animate-pulse">
              --.--
            </span>
            <Badge className="border-gold/40 bg-gold/20 text-gold-light">
              ROLLING
            </Badge>
          </div>
        ) : hasResult ? (
          <div className="flex items-center gap-3">
            <span
              className={`font-mono text-4xl font-bold tracking-tight ${
                won ? 'text-win' : 'text-lose'
              }`}
            >
              {Number(rollResult).toFixed(2)}
            </span>
            <Badge
              className={
                won
                  ? 'border-win/50 bg-win/20 text-win font-semibold'
                  : 'border-lose/50 bg-lose/20 text-lose font-semibold'
              }
            >
              {won ? 'WIN' : 'LOSS'}
            </Badge>
          </div>
        ) : (
          <div className="flex items-center gap-2">
            <span className="font-mono text-3xl font-semibold tracking-tight text-white/70">
              00.00
            </span>
            <Badge
              variant="outline"
              className="border-gold/40 text-gold/80"
            >
              READY
            </Badge>
          </div>
        )}
        <p className="text-xs text-white/60">
          Pip Face #{face} &bull; Range 0.00 &ndash; 99.99
        </p>
      </div>
    </div>
  );
}

function CubeFace({ face, transform }) {
  return (
    <div
      className="absolute inset-0 flex items-center justify-center rounded-xl border border-gold/40 bg-felt-dark/95 p-2 shadow-inner backface-hidden"
      style={{
        transform,
        backfaceVisibility: 'hidden',
      }}
    >
      <img
        src={FACE_IMAGES[face]}
        alt={`Dice face ${face}`}
        className="h-full w-full rounded-lg object-contain select-none"
        draggable={false}
      />
    </div>
  );
}

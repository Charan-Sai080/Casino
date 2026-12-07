import { AnimatePresence, motion } from 'framer-motion';

const CONFETTI_COLORS = [
  '#d4af37', // gold
  '#f0d060', // gold-light
  '#27ae60', // emerald win
  '#38bdf8', // sky
  '#fb7185', // rose
  '#a78bfa', // violet
];

const PARTICLES = Array.from({ length: 28 }, (_, i) => {
  const fromLeft = i % 2 === 0;
  const angleSpread = (i % 7) * 14 - 35;
  const distanceX = (fromLeft ? 1 : -1) * (120 + (i * 37) % 240);
  const peakY = -(90 + (i * 29) % 160);
  return {
    id: i,
    fromLeft,
    startX: fromLeft ? '8%' : '92%',
    distanceX,
    peakY,
    rotate: (i % 2 === 0 ? 1 : -1) * (180 + (i * 45) % 360),
    color: CONFETTI_COLORS[i % CONFETTI_COLORS.length],
    size: i % 3 === 0 ? 10 : 7,
    delay: (i % 4) * 0.04,
  };
});

/**
 * Renders celebratory confetti poppers on win and an attention-grabbing
 * crimson vignette pulse on loss.
 */
export default function ResultFeedback({ status = null, triggerKey = 0 }) {
  return (
    <AnimatePresence>
      {status === 'win' && (
        <motion.div
          key={`win-${triggerKey}`}
          initial={{ opacity: 1 }}
          animate={{ opacity: 1 }}
          exit={{ opacity: 0 }}
          transition={{ duration: 0.4 }}
          className="pointer-events-none fixed inset-0 z-50 overflow-hidden"
          aria-hidden="true"
        >
          {/* Left & Right Party Popper Emojis/Badges */}
          <motion.div
            initial={{ scale: 0.4, opacity: 0, rotate: -25 }}
            animate={{ scale: [0.4, 1.3, 1], opacity: [0, 1, 0], rotate: 0 }}
            transition={{ duration: 1.4, ease: 'easeOut' }}
            className="absolute bottom-20 left-6 text-4xl sm:left-12 sm:text-5xl"
          >
            🎉
          </motion.div>
          <motion.div
            initial={{ scale: 0.4, opacity: 0, rotate: 25 }}
            animate={{ scale: [0.4, 1.3, 1], opacity: [0, 1, 0], rotate: 0 }}
            transition={{ duration: 1.4, ease: 'easeOut' }}
            className="absolute bottom-20 right-6 text-4xl sm:right-12 sm:text-5xl"
          >
            🎊
          </motion.div>

          {/* Confetti Ribbons */}
          {PARTICLES.map((p) => (
            <motion.span
              key={p.id}
              initial={{
                left: p.startX,
                bottom: '12%',
                x: 0,
                y: 0,
                opacity: 1,
                scale: 0.6,
                rotate: 0,
              }}
              animate={{
                x: p.distanceX,
                y: [0, p.peakY, 180],
                opacity: [1, 1, 0],
                scale: [0.6, 1.15, 0.8],
                rotate: p.rotate,
              }}
              transition={{
                duration: 1.5,
                delay: p.delay,
                ease: [0.16, 1, 0.3, 1],
              }}
              style={{
                position: 'absolute',
                width: `${p.size}px`,
                height: `${p.size * 1.6}px`,
                backgroundColor: p.color,
                borderRadius: '2px',
              }}
            />
          ))}
        </motion.div>
      )}

      {status === 'loss' && (
        <motion.div
          key={`loss-${triggerKey}`}
          initial={{ opacity: 0 }}
          animate={{ opacity: [0, 0.85, 0.35, 0.7, 0] }}
          exit={{ opacity: 0 }}
          transition={{ duration: 0.9, ease: 'easeInOut' }}
          className="pointer-events-none fixed inset-0 z-50"
          style={{
            boxShadow: 'inset 0 0 110px 28px rgba(192, 57, 43, 0.75)',
            background:
              'radial-gradient(ellipse at center, transparent 45%, rgba(192, 57, 43, 0.32) 100%)',
          }}
          aria-hidden="true"
        />
      )}
    </AnimatePresence>
  );
}

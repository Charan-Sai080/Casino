import { motion } from 'framer-motion';
import { cn } from '@/lib/utils';

/**
 * Returns the Tailwind text color class for a given card suit.
 * @param {string | null | undefined} suit
 * @returns {string}
 */
export function getSuitColorClass(suit) {
  if (!suit) return 'text-gray-900';
  const normalized = suit.toUpperCase();
  if (normalized === 'HEARTS' || normalized === 'DIAMONDS') {
    return 'text-red-500';
  }
  return 'text-gray-900';
}

/**
 * Resolves the SVG asset path for a Blackjack CardView object.
 * @param {{ code?: string, rank?: string | null, suit?: string | null, hidden?: boolean } | null | undefined} card
 * @returns {string}
 */
export function getCardImageSrc(card) {
  if (!card || card.hidden || card.code === '??' || !card.rank || !card.suit) {
    return '/cards/back.svg';
  }
  return `/cards/${card.rank.toLowerCase()}-${card.suit.toLowerCase()}.svg`;
}

/**
 * Renders an animated playing card SVG from /public/cards/.
 */
export function Card({ card, index = 0, compact = false, className }) {
  const isHidden = !card || card.hidden || card.code === '??';
  const src = getCardImageSrc(card);
  const label = isHidden
    ? 'Hidden playing card'
    : `${card.rank} of ${card.suit}`;

  return (
    <motion.div
      initial={{ opacity: 0, y: -14, scale: 0.94 }}
      animate={{ opacity: 1, y: 0, scale: 1 }}
      transition={{
        duration: 0.25,
        delay: Math.min(index * 0.07, 0.35),
        ease: 'easeOut',
      }}
      className={cn(
        'relative shrink-0 select-none overflow-hidden rounded-lg shadow-lg',
        compact ? 'w-12 aspect-[2/3] sm:w-14' : 'w-20 aspect-[2/3] sm:w-24',
        className
      )}
    >
      <img
        src={src}
        alt={label}
        draggable={false}
        className="h-full w-full object-contain"
      />
    </motion.div>
  );
}

export default Card;

import { clsx } from "clsx";
import { twMerge } from "tailwind-merge";

export function cn(...inputs) {
  return twMerge(clsx(inputs));
}

/**
 * Returns dynamic bet increment/decrement step based on current bet amount:
 *   1 - 400    -> 50
 *   401 - 900  -> 100
 *   901 - 4999 -> 500
 *   5000+      -> 1000
 */
export function getDynamicBetStep(amount) {
  const n = Number(amount) || 0;
  if (n <= 400) return 50;
  if (n <= 900) return 100;
  if (n < 5000) return 500;
  return 1000;
}

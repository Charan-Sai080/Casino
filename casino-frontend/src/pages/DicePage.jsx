import { useCallback, useEffect, useRef, useState } from 'react';
import { Link } from 'react-router';
import { Controller, useForm } from 'react-hook-form';
import { zodResolver } from '@hookform/resolvers/zod';
import { z } from 'zod';
import { toast } from 'sonner';
import { motion } from 'framer-motion';
import {
  ChevronLeft,
  ChevronRight,
  Dices,
  Info,
  RefreshCw,
  ShieldCheck,
} from 'lucide-react';
import Dice3D from '@/components/Dice3D';
import ResultFeedback from '@/components/ResultFeedback';
import { useCasinoStore } from '@/store/useCasinoStore';
import { getDynamicBetStep } from '@/lib/utils';
import {
  createIdempotencyKey,
  extractApiError,
  getDiceHistory,
  placeDiceBet,
} from '@/lib/api';
import { playSound } from '@/lib/sound';
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from '@/components/ui/card';
import { Button } from '@/components/ui/button';
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
  DialogTrigger,
} from '@/components/ui/dialog';
import { Input } from '@/components/ui/input';
import { Slider } from '@/components/ui/slider';
import { Badge } from '@/components/ui/badge';
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table';

const QUICK_CHIPS = [
  { value: 100, src: '/chips/chip-100.png', label: '100' },
  { value: 500, src: '/chips/chip-500.png', label: '500' },
  { value: 1000, src: '/chips/chip-1000.png', label: '1K' },
  { value: 5000, src: '/chips/chip-5000.png', label: '5K' },
];

const diceBetSchema = z.object({
  betAmount: z.coerce
    .number({ invalid_type_error: 'Enter a valid whole number' })
    .int('Bet must be a whole number (no decimals)')
    .min(1, 'Minimum bet is 1'),
  condition: z.enum(['UNDER', 'OVER']),
  target: z.coerce
    .number({ invalid_type_error: 'Enter a valid target' })
    .min(1.0, 'Target must be at least 1.00')
    .max(98.0, 'Target must be at most 98.00')
    .refine(
      (val) =>
        Number.isFinite(val) &&
        Math.abs(val * 100 - Math.round(val * 100)) < 1e-6,
      'Max 2 decimal places allowed'
    ),
});

export default function DicePage() {
  const balance = useCasinoStore((s) => s.balance);
  const setBalance = useCasinoStore((s) => s.setBalance);

  const [isRolling, setIsRolling] = useState(false);
  const [isSettling, setIsSettling] = useState(false);
  const [lastRoll, setLastRoll] = useState(null);
  const [rollCount, setRollCount] = useState(0);

  const [history, setHistory] = useState([]);
  const [page, setPage] = useState(0);
  const [totalPages, setTotalPages] = useState(0);
  const [historyLoading, setHistoryLoading] = useState(false);
  const [feedback, setFeedback] = useState({ status: null, key: 0 });

  const settleTimerRef = useRef(null);
  const feedbackTimerRef = useRef(null);

  useEffect(() => {
    return () => {
      if (settleTimerRef.current) {
        clearTimeout(settleTimerRef.current);
      }
      if (feedbackTimerRef.current) {
        clearTimeout(feedbackTimerRef.current);
      }
    };
  }, []);

  const {
    control,
    register,
    handleSubmit,
    setValue,
    watch,
    formState: { errors },
  } = useForm({
    resolver: zodResolver(diceBetSchema),
    defaultValues: {
      betAmount: 100,
      condition: 'UNDER',
      target: 50.0,
    },
  });

  const watchedBet = watch('betAmount');
  const watchedCondition = watch('condition');
  const watchedTarget = watch('target');

  const safeTarget = Math.min(
    98,
    Math.max(1, Number.isFinite(Number(watchedTarget)) ? Number(watchedTarget) : 50)
  );
  const winChance =
    watchedCondition === 'UNDER' ? safeTarget : 99.99 - safeTarget;
  const multiplier = winChance > 0 ? 99.0 / winChance : 0;
  const safeBet =
    Number.isFinite(Number(watchedBet)) && Number(watchedBet) > 0
      ? Number(watchedBet)
      : 0;
  const potentialPayout = safeBet * multiplier;

  const fetchHistory = useCallback(async (targetPage = 0) => {
    setHistoryLoading(true);
    try {
      const data = await getDiceHistory({ page: targetPage, size: 10 });
      setHistory(Array.isArray(data?.content) ? data.content : []);
      setTotalPages(Number(data?.totalPages ?? 0));
    } catch (err) {
      toast.error(extractApiError(err));
    } finally {
      setHistoryLoading(false);
    }
  }, []);

  useEffect(() => {
    fetchHistory(page);
  }, [fetchHistory, page]);

  const applyBetAmount = (nextVal) => {
    const prev = Number(watchedBet) || 0;
    const clamped = Math.max(1, Math.round(nextVal));
    setValue('betAmount', clamped, { shouldValidate: true });
    if (clamped !== prev) {
      playSound(clamped > prev ? 'bet-up' : 'bet-down');
    }
  };

  const betStep = getDynamicBetStep(watchedBet);

  const handleStep = (delta) => {
    const current = Math.round(Number(watchedBet) || 0);
    const next = Math.max(1, current + delta);
    const maxAllowed =
      balance !== null && balance !== undefined ? Math.floor(Number(balance)) : next;
    applyBetAmount(delta > 0 && maxAllowed > 0 ? Math.min(next, maxAllowed) : next);
  };

  const handleHalf = () => {
    const current = Number(watchedBet) || 0;
    applyBetAmount(current > 1 ? Math.floor(current / 2) : 1);
  };

  const handleDouble = () => {
    const current = Number(watchedBet) || 0;
    const next = current > 0 ? current * 2 : 100;
    const maxAllowed =
      balance !== null && balance !== undefined ? Math.floor(Number(balance)) : next;
    applyBetAmount(Math.min(next, maxAllowed > 0 ? maxAllowed : next));
  };

  const handleMax = () => {
    if (balance === null || balance === undefined || Math.floor(Number(balance)) < 1) {
      toast.error('No available balance to bet.');
      return;
    }
    applyBetAmount(Math.floor(Number(balance)));
  };

  const onSubmit = async (values) => {
    if (isRolling || isSettling) return;
    if (balance !== null && balance !== undefined && Number(values.betAmount) > Number(balance)) {
      toast.error('Insufficient wallet balance for this bet.');
      return;
    }

    playSound('dice-roll');
    setIsRolling(true);
    setIsSettling(true);

    const idempotencyKey = createIdempotencyKey();

    try {
      const res = await placeDiceBet(
        {
          betAmount: Number(values.betAmount),
          target: Number(Number(values.target).toFixed(2)),
          condition: values.condition,
        },
        idempotencyKey
      );

      setLastRoll(res);
      setRollCount((c) => c + 1);
      setIsRolling(false);

      if (settleTimerRef.current) {
        clearTimeout(settleTimerRef.current);
      }

      settleTimerRef.current = setTimeout(() => {
        setIsSettling(false);

        if (res?.newBalance !== undefined && res?.newBalance !== null) {
          setBalance(res.newBalance);
        }

        const rollStr = Number(res.rollResult).toFixed(2);
        const nextStatus = res.won ? 'win' : 'loss';
        setFeedback((prev) => ({ status: nextStatus, key: prev.key + 1 }));
        if (feedbackTimerRef.current) clearTimeout(feedbackTimerRef.current);
        feedbackTimerRef.current = setTimeout(() => {
          setFeedback((prev) => ({ ...prev, status: null }));
        }, 1700);

        if (res.won) {
          playSound('win');
          toast.success(
            `You won ${Number(res.payout).toFixed(4)} credits! Rolled ${rollStr}.`
          );
        } else {
          playSound('lose');
          toast.error(`Rolled ${rollStr}. Better luck next roll!`);
        }

        if (page === 0) {
          fetchHistory(0);
        } else {
          setPage(0);
        }
      }, 1500);
    } catch (err) {
      setIsRolling(false);
      setIsSettling(false);
      toast.error(extractApiError(err));
    }
  };

  const isBusy = isRolling || isSettling;

  return (
    <div className="space-y-6">
      <ResultFeedback status={feedback.status} triggerKey={feedback.key} />
      <div className="grid grid-cols-1 gap-6 lg:grid-cols-12">
        {/* Left/Top: Betting Panel */}
        <Card className="border-gold/30 bg-felt/85 text-white shadow-2xl backdrop-blur-sm lg:col-span-5">
          <CardHeader>
            <CardTitle className="flex items-center gap-2 font-heading text-2xl text-gold">
              <Dices className="h-6 w-6" />
              Provably Fair Dice
            </CardTitle>
            <CardDescription className="text-white/70">
              Choose your target, pick Under or Over, and roll 0.00&ndash;99.99.
            </CardDescription>
          </CardHeader>

          <CardContent>
            <form onSubmit={handleSubmit(onSubmit)} className="space-y-5">
              {/* Bet Amount */}
              <div className="space-y-2">
                <div className="flex items-center justify-between text-xs uppercase tracking-wider text-white/70">
                  <label htmlFor="betAmount">Bet Amount</label>
                  <span className="font-mono text-gold-light">
                    Bal:{' '}
                    {balance !== null && balance !== undefined
                      ? Number(balance).toFixed(2)
                      : '--'}
                  </span>
                </div>

                <div className="flex items-center gap-1.5">
                  <Button
                    type="button"
                    variant="outline"
                    size="sm"
                    disabled={isBusy}
                    onClick={() => handleStep(-betStep)}
                    className="border-gold/30 bg-felt-dark/80 px-2 font-mono text-white hover:bg-gold/20 hover:text-gold-light"
                  >
                    -{betStep}
                  </Button>
                  <Input
                    id="betAmount"
                    type="number"
                    step="1"
                    min="1"
                    disabled={isBusy}
                    className="border-gold/30 bg-felt-dark/90 font-mono text-white placeholder:text-white/40 focus-visible:border-gold"
                    {...register('betAmount')}
                  />
                  <Button
                    type="button"
                    variant="outline"
                    size="sm"
                    disabled={isBusy}
                    onClick={() => handleStep(betStep)}
                    className="border-gold/30 bg-felt-dark/80 px-2 font-mono text-white hover:bg-gold/20 hover:text-gold-light"
                  >
                    +{betStep}
                  </Button>
                  <Button
                    type="button"
                    variant="outline"
                    size="sm"
                    disabled={isBusy}
                    onClick={handleHalf}
                    className="border-gold/30 bg-felt-dark/80 text-white hover:bg-gold/20 hover:text-gold-light"
                  >
                    1/2
                  </Button>
                  <Button
                    type="button"
                    variant="outline"
                    size="sm"
                    disabled={isBusy}
                    onClick={handleDouble}
                    className="border-gold/30 bg-felt-dark/80 text-white hover:bg-gold/20 hover:text-gold-light"
                  >
                    2x
                  </Button>
                  <Button
                    type="button"
                    variant="outline"
                    size="sm"
                    disabled={isBusy}
                    onClick={handleMax}
                    className="border-gold/30 bg-felt-dark/80 text-gold hover:bg-gold/20 hover:text-gold-light"
                  >
                    MAX
                  </Button>
                </div>

                {errors.betAmount && (
                  <p className="text-xs text-red-400">
                    {errors.betAmount.message}
                  </p>
                )}

                {/* Quick Chips */}
                <div className="grid grid-cols-4 gap-2 pt-1">
                  {QUICK_CHIPS.map((chip) => (
                    <button
                      key={chip.value}
                      type="button"
                      disabled={isBusy}
                      onClick={() => applyBetAmount(chip.value)}
                      className="flex items-center justify-center gap-1.5 rounded-lg border border-gold/25 bg-felt-dark/70 px-2 py-1.5 text-xs font-mono text-white transition hover:border-gold/60 hover:bg-gold/15 disabled:opacity-50"
                    >
                      <img
                        src={chip.src}
                        alt={`Chip ${chip.label}`}
                        className="h-5 w-5 object-contain"
                      />
                      <span>{chip.label}</span>
                    </button>
                  ))}
                </div>
              </div>

              {/* Condition Toggle */}
              <div className="space-y-2">
                <span className="block text-xs uppercase tracking-wider text-white/70">
                  Condition
                </span>
                <Controller
                  name="condition"
                  control={control}
                  render={({ field }) => (
                    <div className="grid grid-cols-2 gap-2">
                      <Button
                        type="button"
                        disabled={isBusy}
                        onClick={() => field.onChange('UNDER')}
                        className={
                          field.value === 'UNDER'
                            ? 'bg-gold text-felt-dark font-semibold hover:bg-gold-light'
                            : 'border border-gold/30 bg-felt-dark/80 text-white hover:bg-gold/15'
                        }
                      >
                        Roll Under
                      </Button>
                      <Button
                        type="button"
                        disabled={isBusy}
                        onClick={() => field.onChange('OVER')}
                        className={
                          field.value === 'OVER'
                            ? 'bg-gold text-felt-dark font-semibold hover:bg-gold-light'
                            : 'border border-gold/30 bg-felt-dark/80 text-white hover:bg-gold/15'
                        }
                      >
                        Roll Over
                      </Button>
                    </div>
                  )}
                />
              </div>

              {/* Target Slider + Input */}
              <div className="space-y-3">
                <div className="flex items-center justify-between">
                  <label
                    htmlFor="target"
                    className="text-xs uppercase tracking-wider text-white/70"
                  >
                    Target (1.00 &ndash; 98.00)
                  </label>
                  <Input
                    id="target"
                    type="number"
                    step="0.01"
                    min="1.00"
                    max="98.00"
                    disabled={isBusy}
                    className="h-8 w-24 border-gold/30 bg-felt-dark/90 text-right font-mono text-sm text-white focus-visible:border-gold"
                    {...register('target')}
                  />
                </div>

                <Controller
                  name="target"
                  control={control}
                  render={({ field }) => (
                    <Slider
                      min={1}
                      max={98}
                      step={0.01}
                      disabled={isBusy}
                      value={[
                        Math.min(
                          98,
                          Math.max(1, Number(field.value) || 50)
                        ),
                      ]}
                      onValueChange={([val]) =>
                        field.onChange(Number(val.toFixed(2)))
                      }
                      className="[&_[data-slot=slider-range]]:bg-gold [&_[data-slot=slider-thumb]]:border-gold [&_[data-slot=slider-track]]:bg-felt-dark"
                    />
                  )}
                />

                {errors.target && (
                  <p className="text-xs text-red-400">{errors.target.message}</p>
                )}
              </div>

              {/* Live Preview Stats */}
              <div className="grid grid-cols-3 gap-2 rounded-lg border border-gold/25 bg-felt-dark/80 p-3 text-center">
                <div>
                  <div className="text-[11px] uppercase tracking-wider text-white/60">
                    Win Chance
                  </div>
                  <div className="font-mono text-sm font-semibold text-white">
                    {winChance.toFixed(2)}%
                  </div>
                </div>
                <div>
                  <div className="text-[11px] uppercase tracking-wider text-white/60">
                    Multiplier
                  </div>
                  <div className="font-mono text-sm font-semibold text-gold-light">
                    {multiplier.toFixed(4)}x
                  </div>
                </div>
                <div>
                  <div className="text-[11px] uppercase tracking-wider text-white/60">
                    Payout
                  </div>
                  <div className="font-mono text-sm font-semibold text-win">
                    {potentialPayout.toFixed(4)}
                  </div>
                </div>
              </div>

              {/* Submit Button */}
              <Button
                type="submit"
                disabled={isBusy}
                className="w-full bg-gold py-6 text-base font-bold tracking-wide text-felt-dark shadow-lg transition hover:bg-gold-light disabled:opacity-60"
              >
                {isBusy ? 'ROLLING DICE...' : 'PLACE BET'}
              </Button>
            </form>
          </CardContent>
        </Card>

        {/* Right/Bottom: Result Display */}
        <motion.div
          key={`dice-card-${feedback.status === 'loss' ? feedback.key : 'idle'}`}
          animate={
            feedback.status === 'loss'
              ? { x: [0, -10, 10, -8, 8, -4, 4, 0] }
              : { x: 0 }
          }
          transition={{ duration: 0.45 }}
          className="lg:col-span-7 flex"
        >
        <Card
          className={`w-full border-gold/30 bg-felt/85 text-white shadow-2xl backdrop-blur-sm flex flex-col justify-between transition-shadow duration-300 ${
            feedback.status === 'loss'
              ? 'border-lose ring-2 ring-lose/60'
              : feedback.status === 'win'
                ? 'border-win ring-2 ring-win/60'
                : ''
          }`}
        >
          <CardHeader>
            <div className="flex items-center justify-between gap-2">
              <div>
                <CardTitle className="font-heading text-2xl text-gold">
                  Table Roll
                </CardTitle>
                <CardDescription className="text-white/70">
                  1% house edge &bull; HMAC-SHA256 provably fair outcome
                </CardDescription>
              </div>
              <Dialog>
                <DialogTrigger asChild>
                  <Button
                    type="button"
                    variant="outline"
                    size="icon"
                    aria-label="Dice rules and edge cases"
                    className="h-8 w-8 shrink-0 rounded-full border-gold/35 bg-felt-dark/80 text-gold-light hover:bg-gold/20 hover:text-gold"
                  >
                    <Info className="h-4 w-4" />
                  </Button>
                </DialogTrigger>
                <DialogContent className="border-gold/30 bg-felt-dark text-white sm:max-w-xl max-h-[85vh] overflow-y-auto">
                  <DialogHeader>
                    <DialogTitle className="font-heading text-xl text-gold">
                      How Provably Fair Dice Works (0.00 &ndash; 99.99)
                    </DialogTitle>
                    <DialogDescription className="text-white/70">
                      This is 100-sided crypto percentile dice &mdash; not standard 1&ndash;6 craps.
                    </DialogDescription>
                  </DialogHeader>
                  <div className="space-y-4 text-sm text-white/85">
                    <div>
                      <h4 className="font-semibold text-gold-light">1. What Makes This Different From 6-Sided Casino Dice?</h4>
                      <p className="mt-1 text-white/75">
                        Instead of rolling two 1&ndash;6 cubes, the game picks a random decimal number from{' '}
                        <span className="font-mono text-white">0.00</span> to <span className="font-mono text-white">99.99</span>{' '}
                        (10,000 possible outcomes). The 3D cube visual simply maps that result to faces 1&ndash;6 for display.
                      </p>
                    </div>

                    <div>
                      <h4 className="font-semibold text-gold-light">2. You Control Your Own Odds</h4>
                      <p className="mt-1 text-white/75">
                        Slide the <strong>Target</strong> (<span className="font-mono text-white">1.00 &ndash; 98.00</span>) and pick{' '}
                        <strong>Roll Under</strong> or <strong>Roll Over</strong>:
                      </p>
                      <ul className="mt-1.5 list-disc space-y-1 pl-5 text-white/75">
                        <li><strong>Safe Bet:</strong> Target <span className="font-mono text-white">75.00</span> + <em>Roll Under</em> &rarr; wins on <span className="font-mono text-white">0.00 &ndash; 74.99</span> (75% chance, <span className="font-mono text-white">1.32x</span> payout).</li>
                        <li><strong>50/50 Bet:</strong> Target <span className="font-mono text-white">50.00</span> + <em>Roll Under</em> &rarr; wins on <span className="font-mono text-white">0.00 &ndash; 49.99</span> (50% chance, <span className="font-mono text-white">1.98x</span> payout).</li>
                        <li><strong>Jackpot Bet:</strong> Target <span className="font-mono text-white">90.00</span> + <em>Roll Over</em> &rarr; wins on <span className="font-mono text-white">90.01 &ndash; 99.99</span> (9.99% chance, <span className="font-mono text-white">9.91x</span> payout!).</li>
                      </ul>
                    </div>

                    <div>
                      <h4 className="font-semibold text-gold-light">3. Edge Cases &amp; Payout Math</h4>
                      <ul className="mt-1 list-disc space-y-1 pl-5 text-white/75">
                        <li><strong>Landing Exactly on Target = Loss:</strong> <em>Roll Under</em> requires strictly <span className="font-mono text-white">roll &lt; target</span>, and <em>Roll Over</em> requires strictly <span className="font-mono text-white">roll &gt; target</span>.</li>
                        <li><strong>1% House Edge:</strong> Payout multiplier is <span className="font-mono text-white">99.00 / winChance</span> (that&rsquo;s why a 50% bet pays <span className="font-mono text-white">1.98x</span> instead of <span className="font-mono text-white">2.00x</span>).</li>
                        <li><strong>Provably Fair:</strong> Every roll is computed from <span className="font-mono text-white">HMAC-SHA256(serverSeed, clientSeed:nonce)</span> and can be verified in the <em>Fairness</em> tab after rotating your seed.</li>
                      </ul>
                    </div>
                  </div>
                </DialogContent>
              </Dialog>
              {lastRoll && !isBusy && (
                <Link
                  to={`/fairness?type=DICE&serverSeedHash=${encodeURIComponent(lastRoll.serverSeedHash || '')}&clientSeed=${encodeURIComponent(lastRoll.clientSeed || '')}&nonce=${lastRoll.nonce ?? 0}`}
                  className="inline-flex items-center gap-1.5 rounded-md border border-gold/30 bg-felt-dark/80 px-2.5 py-1.5 text-xs text-gold-light transition hover:border-gold hover:bg-gold/15"
                >
                  <ShieldCheck className="h-3.5 w-3.5" />
                  Verify #{lastRoll.nonce}
                </Link>
              )}
            </div>
          </CardHeader>

          <CardContent className="flex flex-1 flex-col items-center justify-center">
            <Dice3D
              rollResult={lastRoll?.rollResult ?? null}
              won={lastRoll?.won ?? null}
              isRolling={isRolling}
              rollCount={rollCount}
            />

            {lastRoll && !isBusy && (
              <div className="mt-4 grid w-full max-w-md grid-cols-3 gap-3 rounded-lg border border-gold/20 bg-felt-dark/75 p-3 text-center text-xs">
                <div>
                  <span className="block text-white/55">Condition</span>
                  <span className="font-mono font-semibold text-white">
                    {lastRoll.condition} {Number(lastRoll.target).toFixed(2)}
                  </span>
                </div>
                <div>
                  <span className="block text-white/55">Multiplier</span>
                  <span className="font-mono font-semibold text-gold-light">
                    {Number(lastRoll.multiplier).toFixed(4)}x
                  </span>
                </div>
                <div>
                  <span className="block text-white/55">Payout</span>
                  <span
                    className={`font-mono font-semibold ${
                      lastRoll.won ? 'text-win' : 'text-white/70'
                    }`}
                  >
                    {Number(lastRoll.payout).toFixed(4)}
                  </span>
                </div>
              </div>
            )}
          </CardContent>
        </Card>
        </motion.div>
      </div>

      {/* Dice History Table */}
      <Card className="border-gold/30 bg-felt/85 text-white shadow-2xl backdrop-blur-sm">
        <CardHeader className="flex flex-row items-center justify-between space-y-0">
          <div>
            <CardTitle className="font-heading text-xl text-gold">
              Recent Dice Rolls
            </CardTitle>
            <CardDescription className="text-white/70">
              Your latest provably fair dice bets
            </CardDescription>
          </div>
          <Button
            type="button"
            variant="outline"
            size="sm"
            disabled={historyLoading}
            onClick={() => fetchHistory(page)}
            className="border-gold/30 bg-felt-dark/80 text-white hover:bg-gold/15 hover:text-gold-light"
          >
            <RefreshCw
              className={`mr-1.5 h-3.5 w-3.5 ${historyLoading ? 'animate-spin' : ''}`}
            />
            Refresh
          </Button>
        </CardHeader>

        <CardContent>
          <Table>
            <TableHeader>
              <TableRow className="border-gold/20 hover:bg-transparent">
                <TableHead className="w-10 text-gold/80" />
                <TableHead className="text-gold/80">Condition</TableHead>
                <TableHead className="text-gold/80">Roll</TableHead>
                <TableHead className="text-gold/80">Bet</TableHead>
                <TableHead className="text-gold/80">Multiplier</TableHead>
                <TableHead className="text-gold/80">Payout</TableHead>
                <TableHead className="text-gold/80">Outcome</TableHead>
                <TableHead className="text-right text-gold/80">
                  Fairness
                </TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {history.length === 0 ? (
                <TableRow className="border-gold/15 hover:bg-transparent">
                  <TableCell
                    colSpan={8}
                    className="py-8 text-center text-white/60"
                  >
                    {historyLoading
                      ? 'Loading dice history...'
                      : 'No dice rolls yet. Place your first bet above!'}
                  </TableCell>
                </TableRow>
              ) : (
                history.map((item) => (
                  <TableRow
                    key={item.betId}
                    className="border-gold/15 hover:bg-felt-dark/40"
                  >
                    <TableCell>
                      <img
                        src="/chips/chip-100.png"
                        alt="Bet chip"
                        className="h-5 w-5 object-contain"
                      />
                    </TableCell>
                    <TableCell className="font-mono text-xs">
                      {item.condition} {Number(item.target).toFixed(2)}
                    </TableCell>
                    <TableCell className="font-mono font-semibold">
                      {Number(item.rollResult).toFixed(2)}
                    </TableCell>
                    <TableCell className="font-mono text-xs">
                      {Number(item.betAmount).toFixed(4)}
                    </TableCell>
                    <TableCell className="font-mono text-xs text-gold-light">
                      {Number(item.multiplier).toFixed(4)}x
                    </TableCell>
                    <TableCell className="font-mono text-xs">
                      {Number(item.payout).toFixed(4)}
                    </TableCell>
                    <TableCell>
                      <Badge
                        className={
                          item.won
                            ? 'border-win/50 bg-win/20 text-win'
                            : 'border-lose/50 bg-lose/20 text-lose'
                        }
                      >
                        {item.won ? 'WIN' : 'LOSS'}
                      </Badge>
                    </TableCell>
                    <TableCell className="text-right">
                      <Link
                        to={`/fairness?type=DICE&serverSeedHash=${encodeURIComponent(item.serverSeedHash || '')}&clientSeed=${encodeURIComponent(item.clientSeed || '')}&nonce=${item.nonce ?? 0}`}
                        className="inline-flex items-center gap-1 font-mono text-xs text-gold-light hover:underline"
                      >
                        <ShieldCheck className="h-3.5 w-3.5" />
                        #{item.nonce ?? 0}
                      </Link>
                    </TableCell>
                  </TableRow>
                ))
              )}
            </TableBody>
          </Table>

          {/* Pagination */}
          <div className="mt-4 flex items-center justify-between border-t border-gold/20 pt-4 text-xs text-white/70">
            <span>
              Page {totalPages > 0 ? page + 1 : 0} of {totalPages}
            </span>
            <div className="flex items-center gap-2">
              <Button
                type="button"
                variant="outline"
                size="sm"
                disabled={page <= 0 || historyLoading}
                onClick={() => setPage((p) => Math.max(0, p - 1))}
                className="border-gold/30 bg-felt-dark/80 text-white hover:bg-gold/15 disabled:opacity-40"
              >
                <ChevronLeft className="mr-1 h-4 w-4" />
                Previous
              </Button>
              <Button
                type="button"
                variant="outline"
                size="sm"
                disabled={page + 1 >= totalPages || historyLoading}
                onClick={() => setPage((p) => p + 1)}
                className="border-gold/30 bg-felt-dark/80 text-white hover:bg-gold/15 disabled:opacity-40"
              >
                Next
                <ChevronRight className="ml-1 h-4 w-4" />
              </Button>
            </div>
          </div>
        </CardContent>
      </Card>
    </div>
  );
}

import { useCallback, useEffect, useRef, useState } from 'react';
import { Link } from 'react-router';
import { useForm } from 'react-hook-form';
import { zodResolver } from '@hookform/resolvers/zod';
import { z } from 'zod';
import { toast } from 'sonner';
import { motion } from 'framer-motion';
import {
  ChevronLeft,
  ChevronRight,
  Coins,
  Flag,
  Hand,
  Info,
  Plus,
  RefreshCw,
  ShieldCheck,
  Sparkles,
  Split,
} from 'lucide-react';
import CardComponent from '@/components/Card';
import ResultFeedback from '@/components/ResultFeedback';
import { useBlackjackSocket } from '@/hooks/useBlackjackSocket';
import { useCasinoStore } from '@/store/useCasinoStore';
import { getDynamicBetStep } from '@/lib/utils';
import {
  createIdempotencyKey,
  extractApiError,
  getActiveBlackjackRound,
  getBlackjackHistory,
  performBlackjackAction,
  startBlackjackRound,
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

const blackjackBetSchema = z.object({
  betAmount: z.coerce
    .number({ invalid_type_error: 'Enter a valid whole number' })
    .int('Bet must be a whole number (no decimals)')
    .min(1, 'Minimum bet is 1'),
});

function getOutcomeMeta(outcome) {
  switch (outcome) {
    case 'PLAYER_BLACKJACK':
      return {
        label: 'BLACKJACK',
        detail: 'Natural Blackjack (3:2)',
        badgeClass: 'border-gold/60 bg-gold/25 text-gold-light',
        bannerClass: 'border-gold/60 bg-gold/20 text-gold-light',
        tone: 'win',
      };
    case 'PLAYER_WIN':
      return {
        label: 'WIN',
        detail: 'Player Beats Dealer',
        badgeClass: 'border-win/50 bg-win/20 text-win',
        bannerClass: 'border-win/50 bg-win/20 text-emerald-200',
        tone: 'win',
      };
    case 'DEALER_BUST':
      return {
        label: 'WIN',
        detail: 'Dealer Busts',
        badgeClass: 'border-win/50 bg-win/20 text-win',
        bannerClass: 'border-win/50 bg-win/20 text-emerald-200',
        tone: 'win',
      };
    case 'PUSH':
      return {
        label: 'PUSH',
        detail: 'Tie — House Wins (Bet Lost)',
        badgeClass: 'border-lose/50 bg-lose/20 text-lose',
        bannerClass: 'border-lose/50 bg-lose/20 text-red-200',
        tone: 'loss',
      };
    case 'PLAYER_BUST':
      return {
        label: 'LOSS',
        detail: 'Player Busts',
        badgeClass: 'border-lose/50 bg-lose/20 text-lose',
        bannerClass: 'border-lose/50 bg-lose/20 text-red-200',
        tone: 'loss',
      };
    case 'SURRENDER':
      return {
        label: 'SURRENDER',
        detail: 'Surrendered — Half Bet Returned',
        badgeClass: 'border-amber-400/50 bg-amber-500/20 text-amber-200',
        bannerClass: 'border-amber-400/50 bg-amber-500/20 text-amber-100',
        tone: 'loss',
      };
    case 'DEALER_WIN':
    default:
      return {
        label: 'LOSS',
        detail: 'Dealer Wins',
        badgeClass: 'border-lose/50 bg-lose/20 text-lose',
        bannerClass: 'border-lose/50 bg-lose/20 text-red-200',
        tone: 'loss',
      };
  }
}

export default function BlackjackPage() {
  const balance = useCasinoStore((s) => s.balance);
  const setBalance = useCasinoStore((s) => s.setBalance);
  const refreshBalance = useCasinoStore((s) => s.refreshBalance);

  const [round, setRound] = useState(null);
  const [isDealing, setIsDealing] = useState(false);
  const [isActing, setIsActing] = useState(false);

  const [history, setHistory] = useState([]);
  const [page, setPage] = useState(0);
  const [totalPages, setTotalPages] = useState(0);
  const [historyLoading, setHistoryLoading] = useState(false);
  const [feedback, setFeedback] = useState({ status: null, key: 0 });

  const pageRef = useRef(0);
  const lastCompletedRoundIdRef = useRef(null);
  const feedbackTimerRef = useRef(null);

  useEffect(() => {
    return () => {
      if (feedbackTimerRef.current) clearTimeout(feedbackTimerRef.current);
    };
  }, []);

  useEffect(() => {
    pageRef.current = page;
  }, [page]);

  const {
    register,
    handleSubmit,
    setValue,
    watch,
    formState: { errors },
  } = useForm({
    resolver: zodResolver(blackjackBetSchema),
    defaultValues: {
      betAmount: 100,
    },
  });

  const watchedBet = watch('betAmount');

  const fetchHistory = useCallback(async (targetPage = 0) => {
    setHistoryLoading(true);
    try {
      const data = await getBlackjackHistory({ page: targetPage, size: 10 });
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

  // Initial REST active round check (covers page load if WS is still connecting or down)
  useEffect(() => {
    let mounted = true;
    getActiveBlackjackRound()
      .then((activeRound) => {
        if (mounted && activeRound) {
          setRound(activeRound);
        }
      })
      .catch(() => {
        // Ignore initial active round error
      });
    return () => {
      mounted = false;
    };
  }, []);

  const handleRoundUpdate = useCallback(
    (roundView) => {
      if (!roundView) return;
      setRound(roundView);
      setIsDealing(false);
      setIsActing(false);

      if (roundView.newBalance != null) {
        setBalance(roundView.newBalance);
      } else {
        refreshBalance().catch(() => {});
      }

      const roundStatus = roundView.state ?? roundView.status;
      if (
        roundStatus === 'COMPLETED' &&
        roundView.roundId &&
        lastCompletedRoundIdRef.current !== roundView.roundId
      ) {
        lastCompletedRoundIdRef.current = roundView.roundId;
        const meta = getOutcomeMeta(roundView.outcome);
        const payoutFormatted = Number(roundView.payout ?? 0).toFixed(4);

        if (meta.tone === 'win') {
          playSound('win');
          setFeedback((prev) => ({ status: 'win', key: prev.key + 1 }));
          toast.success(`${meta.label}! Payout: ${payoutFormatted} credits`);
        } else {
          playSound('lose');
          setFeedback((prev) => ({ status: 'loss', key: prev.key + 1 }));
          toast.error(`${meta.label} — ${meta.detail}`);
        }
        if (feedbackTimerRef.current) clearTimeout(feedbackTimerRef.current);
        feedbackTimerRef.current = setTimeout(() => {
          setFeedback((prev) => ({ ...prev, status: null }));
        }, 1700);

        fetchHistory(pageRef.current);
      }
    },
    [fetchHistory, refreshBalance, setBalance]
  );

  const handleSocketError = useCallback((message) => {
    setIsActing(false);
    setIsDealing(false);
    toast.error(message || 'WebSocket error occurred.');
  }, []);

  const { isConnected, sendAction } = useBlackjackSocket({
    onRoundUpdate: handleRoundUpdate,
    onSocketError: handleSocketError,
  });

  const roundStatus = round?.state ?? round?.status;
  const isCompleted = roundStatus === 'COMPLETED';
  const isPlayerTurn =
    roundStatus === 'PLAYER_TURN' || roundStatus === 'IN_PROGRESS';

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
    if (current > 0) applyBetAmount(Math.max(1, Math.floor(current / 2)));
  };

  const handleDouble = () => {
    const current = Number(watchedBet) || 0;
    if (current > 0) {
      const next = current * 2;
      const maxAllowed = balance != null ? Math.floor(Number(balance)) : next;
      applyBetAmount(maxAllowed > 0 ? Math.min(next, maxAllowed) : next);
    }
  };

  const handleMax = () => {
    if (balance != null && Math.floor(Number(balance)) >= 1) {
      applyBetAmount(Math.floor(Number(balance)));
    }
  };

  const onDeal = async (values) => {
    if (isDealing || isPlayerTurn) return;
    if (balance != null && Number(values.betAmount) > Number(balance)) {
      toast.error('Insufficient wallet balance for this bet.');
      return;
    }

    setIsDealing(true);
    playSound('deal');

    try {
      const roundView = await startBlackjackRound(
        { betAmount: Number(values.betAmount) },
        createIdempotencyKey()
      );
      handleRoundUpdate(roundView);
    } catch (err) {
      toast.error(extractApiError(err));
      setIsDealing(false);
    }
  };

  const handleAction = async (action) => {
    if (!round?.roundId || !isPlayerTurn || isActing) return;

    setIsActing(true);
    playSound('deal');

    const sentViaSocket = sendAction(round.roundId, action);
    if (sentViaSocket) {
      return;
    }

    // REST fallback when STOMP is disconnected
    try {
      const updated = await performBlackjackAction(
        round.roundId,
        action,
        createIdempotencyKey()
      );
      handleRoundUpdate(updated);
    } catch (err) {
      toast.error(extractApiError(err));
      setIsActing(false);
    }
  };

  const dealerCards = round?.dealerCards ?? [];
  const playerCards = round?.playerCards ?? [];
  const hasHiddenDealerCard = dealerCards.some(
    (c) => c?.hidden || c?.code === '??'
  );
  const outcomeMeta = isCompleted ? getOutcomeMeta(round?.outcome) : null;
  const activeBet = Number(
    round?.totalBet ?? round?.initialBet ?? watchedBet ?? 0
  );

  return (
    <div className="space-y-6">
      <ResultFeedback status={feedback.status} triggerKey={feedback.key} />
      {/* Main Blackjack Felt Table */}
      <motion.div
        animate={
          feedback.status === 'loss'
            ? { x: [0, -10, 10, -8, 8, -4, 4, 0] }
            : { x: 0 }
        }
        transition={{ duration: 0.45 }}
      >
      <Card
        className={`border-gold/30 bg-felt/85 text-white shadow-2xl backdrop-blur-sm transition-shadow duration-300 ${
          feedback.status === 'loss'
            ? 'border-lose ring-2 ring-lose/60'
            : feedback.status === 'win'
              ? 'border-win ring-2 ring-win/60'
              : ''
        }`}
      >
        <CardHeader className="border-b border-gold/20 pb-4">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div>
              <CardTitle className="flex items-center gap-2 font-heading text-2xl text-gold">
                <Sparkles className="h-5 w-5" />
                Blackjack Table
              </CardTitle>
              <CardDescription className="text-white/70">
                Real-time provably fair Blackjack — Hit, Stand, or Double Down
              </CardDescription>
            </div>

            {/* Top Status Bar */}
            <div className="flex flex-wrap items-center gap-2.5 text-xs">
              {/* STOMP Connection Pill */}
              <div
                className={`inline-flex items-center gap-2 rounded-full border px-3 py-1 font-medium ${
                  isConnected
                    ? 'border-win/40 bg-win/15 text-emerald-200'
                    : 'border-amber-400/40 bg-amber-500/15 text-amber-200'
                }`}
              >
                <span
                  className={`h-2 w-2 rounded-full ${
                    isConnected
                      ? 'animate-pulse bg-emerald-400'
                      : 'bg-amber-400'
                  }`}
                />
                {isConnected ? 'Live' : 'Reconnecting / REST Fallback'}
              </div>

              {/* Active Round ID */}
              <div
                title={round?.roundId || 'No active round'}
                className="rounded-full border border-gold/25 bg-felt-dark/80 px-3 py-1 font-mono text-white/80"
              >
                Round:{' '}
                <span className="text-gold-light">
                  {round?.roundId ? `${round.roundId.slice(0, 8)}…` : '—'}
                </span>
              </div>

              {/* Bet Display */}
              <div className="rounded-full border border-gold/25 bg-felt-dark/80 px-3 py-1 font-mono text-white/80">
                Bet:{' '}
                <span className="font-semibold text-gold-light">
                  {activeBet.toFixed(4)}
                </span>
                {round?.doubled && (
                  <span className="ml-1.5 text-[10px] uppercase text-amber-300">
                    (2x)
                  </span>
                )}
              </div>

              {/* Rules & Edge Cases Info */}
              <Dialog>
                <DialogTrigger asChild>
                  <Button
                    type="button"
                    variant="outline"
                    size="icon"
                    aria-label="Blackjack rules and edge cases"
                    className="h-8 w-8 shrink-0 rounded-full border-gold/35 bg-felt-dark/80 text-gold-light hover:bg-gold/20 hover:text-gold"
                  >
                    <Info className="h-4 w-4" />
                  </Button>
                </DialogTrigger>
                <DialogContent className="border-gold/30 bg-felt-dark text-white sm:max-w-lg">
                  <DialogHeader>
                    <DialogTitle className="font-heading text-xl text-gold">
                      Blackjack Rules &amp; Edge Cases
                    </DialogTitle>
                    <DialogDescription className="text-white/70">
                      Authoritative single-player Blackjack rules, payouts, and edge cases.
                    </DialogDescription>
                  </DialogHeader>
                  <div className="space-y-3 text-sm text-white/85">
                    <div>
                      <h4 className="font-semibold text-gold-light">Core Rules</h4>
                      <ul className="mt-1 list-disc space-y-1 pl-5 text-white/75">
                        <li><strong>Deck &amp; Shuffle:</strong> Uses a <strong>single 52-card deck</strong>, freshly Fisher-Yates shuffled every round (no multi-deck shoe or card carry-over).</li>
                        <li>Get closer to <span className="font-mono text-white">21</span> than the dealer without going over (busting).</li>
                        <li>Aces count as <span className="font-mono text-white">11</span> or <span className="font-mono text-white">1</span> (automatically adjusted to avoid busting). Face cards = <span className="font-mono text-white">10</span>.</li>
                        <li>Dealer stands on all <span className="font-mono text-white">17+</span> (S17) and hits on <span className="font-mono text-white">16</span> or less.</li>
                        <li><strong>Natural Blackjack (3:2):</strong> Ace + 10-value on initial 2 cards pays <span className="font-mono text-white">2.5x</span> total.</li>
                      </ul>
                    </div>
                    <div>
                      <h4 className="font-semibold text-gold-light">Edge Cases &amp; House Rules</h4>
                      <ul className="mt-1 list-disc space-y-1 pl-5 text-white/75">
                        <li><strong>Push (Tie) = Bet Lost:</strong> If your final score ties the dealer&rsquo;s (including mutual natural 21), the house wins ties and the bet is <strong>not returned</strong>.</li>
                        <li><strong>Split Pairs:</strong> On your initial 2-card hand, if both cards have the same point value (e.g. 8-8, K-Q), you may split into two independent hands by matching your initial bet.</li>
                        <li><strong>Surrender:</strong> On your initial 2-card hand, you may forfeit immediately to recover <span className="font-mono text-white">50%</span> of your bet.</li>
                        <li><strong>Double Down:</strong> Doubles your bet (<span className="font-mono text-white">2x</span>), deals 1 card, and automatically stands. Only available on your initial 2-card hand if balance covers the extra bet.</li>
                        <li><strong>Hidden Hole Card &amp; Reconnect:</strong> The dealer&rsquo;s second card stays masked (<span className="font-mono text-white">??</span>) until settlement. Refreshing mid-hand automatically restores your active round.</li>
                      </ul>
                    </div>
                  </div>
                </DialogContent>
              </Dialog>
            </div>
          </div>
        </CardHeader>

        <CardContent className="space-y-6 pt-6">
          {/* Felt Playing Surface */}
          <div className="relative overflow-hidden rounded-2xl border border-gold/25 bg-felt-dark/65 p-5 shadow-inner sm:p-6">
            {/* Dealer Hand Area */}
            <div className="space-y-3">
              <div className="flex items-center justify-between">
                <span className="text-xs font-semibold uppercase tracking-widest text-white/60">
                  Dealer Hand
                </span>
                <Badge className="border-gold/30 bg-felt-dark/90 font-mono text-xs text-gold-light">
                  Score:{' '}
                  {round
                    ? hasHiddenDealerCard
                      ? `${round.dealerScore} + ?`
                      : round.dealerScore
                    : '—'}
                </Badge>
              </div>

              <div className="flex min-h-[120px] flex-wrap items-center gap-3 rounded-xl border border-gold/15 bg-black/20 p-4 sm:min-h-[144px]">
                {dealerCards.length === 0 ? (
                  <p className="w-full text-center text-sm text-white/40">
                    Place a bet and click Deal to start a round
                  </p>
                ) : (
                  dealerCards.map((card, idx) => (
                    <CardComponent
                      key={`dealer-${idx}-${card.code}`}
                      card={card}
                      index={idx}
                    />
                  ))
                )}
              </div>
            </div>

            {/* Outcome Banner (when COMPLETED) */}
            {isCompleted && outcomeMeta && (
              <div
                className={`my-5 flex flex-wrap items-center justify-between gap-3 rounded-xl border px-4 py-3 shadow-lg ${outcomeMeta.bannerClass}`}
              >
                <div className="flex items-center gap-3">
                  <Badge className={`text-sm font-bold ${outcomeMeta.badgeClass}`}>
                    {outcomeMeta.label}
                  </Badge>
                  <span className="text-sm font-medium">{outcomeMeta.detail}</span>
                </div>
                <div className="font-mono text-sm font-semibold">
                  Payout: {Number(round?.payout ?? 0).toFixed(4)}
                </div>
              </div>
            )}

            {!isCompleted && <div className="my-5 border-t border-gold/15" />}

            {/* Player Hand Area */}
            {round?.split ? (
              <div className="grid gap-4 md:grid-cols-2">
                {[
                  {
                    label: 'Hand 1',
                    cards: playerCards,
                    score: round.playerScore,
                    active: isPlayerTurn && round.activeHandIndex === 0,
                  },
                  {
                    label: 'Hand 2',
                    cards: round.splitPlayerCards ?? [],
                    score: round.splitPlayerScore ?? 0,
                    active: isPlayerTurn && round.activeHandIndex === 1,
                  },
                ].map((hand) => (
                  <div
                    key={hand.label}
                    className={`space-y-3 rounded-xl border p-3 transition ${
                      hand.active
                        ? 'border-gold bg-gold/10'
                        : 'border-gold/15 bg-black/20'
                    }`}
                  >
                    <div className="flex items-center justify-between">
                      <span className="flex items-center gap-2 text-xs font-semibold uppercase tracking-widest text-white/75">
                        {hand.label}
                        {hand.active && (
                          <Badge className="bg-gold px-1.5 py-0 text-[10px] font-bold text-felt-dark">
                            ACTIVE
                          </Badge>
                        )}
                      </span>
                      <Badge className="border-gold/30 bg-felt-dark/90 font-mono text-xs text-gold-light">
                        Score: {hand.score}
                      </Badge>
                    </div>
                    <div className="flex min-h-[112px] flex-wrap items-center gap-2.5">
                      {hand.cards.map((card, idx) => (
                        <CardComponent
                          key={`${hand.label}-${idx}-${card.code}`}
                          card={card}
                          index={idx}
                          compact
                        />
                      ))}
                    </div>
                  </div>
                ))}
              </div>
            ) : (
              <div className="space-y-3">
                <div className="flex items-center justify-between">
                  <span className="text-xs font-semibold uppercase tracking-widest text-white/60">
                    Player Hand
                  </span>
                  <Badge className="border-gold/30 bg-felt-dark/90 font-mono text-xs text-gold-light">
                    Score: {round ? round.playerScore : '—'}
                  </Badge>
                </div>

                <div className="flex min-h-[120px] flex-wrap items-center gap-3 rounded-xl border border-gold/15 bg-black/20 p-4 sm:min-h-[144px]">
                  {playerCards.length === 0 ? (
                    <p className="w-full text-center text-sm text-white/40">
                      Your cards will appear here
                    </p>
                  ) : (
                    playerCards.map((card, idx) => (
                      <CardComponent
                        key={`player-${idx}-${card.code}`}
                        card={card}
                        index={idx}
                      />
                    ))
                  )}
                </div>
              </div>
            )}
          </div>

          {/* Controls Area */}
          {isPlayerTurn ? (
            <>
            <div className="flex flex-wrap items-center justify-center gap-3 rounded-xl border border-gold/25 bg-felt-dark/70 p-4">
              <Button
                type="button"
                size="lg"
                disabled={!round?.canHit || isActing}
                onClick={() => handleAction('HIT')}
                className="min-w-[130px] bg-gold font-semibold text-felt-dark hover:bg-gold-light disabled:opacity-45"
              >
                <Plus className="mr-1.5 h-4 w-4" />
                {isActing ? 'Acting...' : 'HIT'}
              </Button>
              <Button
                type="button"
                size="lg"
                variant="outline"
                disabled={!round?.canStand || isActing}
                onClick={() => handleAction('STAND')}
                className="min-w-[130px] border-gold/40 bg-felt-dark text-white hover:bg-gold/15 hover:text-gold-light disabled:opacity-45"
              >
                <Hand className="mr-1.5 h-4 w-4" />
                STAND
              </Button>
              <Button
                type="button"
                size="lg"
                variant="outline"
                disabled={!round?.canDoubleDown || isActing}
                onClick={() => handleAction('DOUBLE_DOWN')}
                className="min-w-[150px] border-amber-400/50 bg-amber-500/15 text-amber-200 hover:bg-amber-500/25 hover:text-amber-100 disabled:opacity-45"
              >
                <Coins className="mr-1.5 h-4 w-4" />
                DOUBLE DOWN
              </Button>
              <Button
                type="button"
                size="lg"
                variant="outline"
                title={
                  round?.canSplit
                    ? 'Split pair into two hands'
                    : 'Available only on your initial 2 cards when both have equal point value (e.g. 8-8, K-Q)'
                }
                disabled={!round?.canSplit || isActing}
                onClick={() => handleAction('SPLIT')}
                className="min-w-[120px] border-sky-400/50 bg-sky-500/15 text-sky-200 hover:bg-sky-500/25 hover:text-sky-100 disabled:opacity-45"
              >
                <Split className="mr-1.5 h-4 w-4" />
                SPLIT
              </Button>
              <Button
                type="button"
                size="lg"
                variant="outline"
                title={
                  round?.canSurrender
                    ? 'Surrender initial hand for 50% refund'
                    : 'Available only on your initial 2-card hand before hitting or splitting'
                }
                disabled={!round?.canSurrender || isActing}
                onClick={() => handleAction('SURRENDER')}
                className="min-w-[140px] border-red-400/50 bg-red-500/15 text-red-200 hover:bg-red-500/25 hover:text-red-100 disabled:opacity-45"
              >
                <Flag className="mr-1.5 h-4 w-4" />
                SURRENDER
              </Button>
            </div>
            {(!round?.canSplit || !round?.canSurrender) && (
              <p className="mt-1 text-center text-xs text-white/55">
                {!round?.canSurrender
                  ? 'Surrender & Split are only available on your initial 2-card hand.'
                  : 'Split unlocks when your initial 2 cards have equal point value (e.g. 8-8, K-Q).'}
              </p>
            )}
            </>
          ) : (
            <form
              onSubmit={handleSubmit(onDeal)}
              className="grid gap-4 rounded-xl border border-gold/25 bg-felt-dark/70 p-4 lg:grid-cols-12 lg:items-end"
            >
              {/* Bet Input + Quick Modifiers */}
              <div className="space-y-2 lg:col-span-5">
                <div className="flex items-center justify-between">
                  <label
                    htmlFor="bj-betAmount"
                    className="text-xs font-medium uppercase tracking-wider text-white/80"
                  >
                    Bet Amount
                  </label>
                  <span className="font-mono text-xs text-white/60">
                    Avail: {balance != null ? Number(balance).toFixed(4) : '—'}
                  </span>
                </div>
                <div className="flex items-center gap-1.5">
                  <Button
                    type="button"
                    variant="outline"
                    size="sm"
                    disabled={isDealing}
                    onClick={() => handleStep(-betStep)}
                    className="border-gold/30 bg-felt-dark/80 px-2 font-mono text-white hover:bg-gold/20 hover:text-gold-light"
                  >
                    -{betStep}
                  </Button>
                  <Input
                    id="bj-betAmount"
                    type="number"
                    step="1"
                    min="1"
                    disabled={isDealing}
                    className="border-gold/30 bg-felt-dark/90 font-mono text-white placeholder:text-white/40 focus-visible:border-gold"
                    {...register('betAmount')}
                  />
                  <Button
                    type="button"
                    variant="outline"
                    size="sm"
                    disabled={isDealing}
                    onClick={() => handleStep(betStep)}
                    className="border-gold/30 bg-felt-dark/80 px-2 font-mono text-white hover:bg-gold/20 hover:text-gold-light"
                  >
                    +{betStep}
                  </Button>
                  <Button
                    type="button"
                    variant="outline"
                    size="sm"
                    disabled={isDealing}
                    onClick={handleHalf}
                    className="border-gold/30 bg-felt-dark/80 text-white hover:bg-gold/20 hover:text-gold-light"
                  >
                    1/2
                  </Button>
                  <Button
                    type="button"
                    variant="outline"
                    size="sm"
                    disabled={isDealing}
                    onClick={handleDouble}
                    className="border-gold/30 bg-felt-dark/80 text-white hover:bg-gold/20 hover:text-gold-light"
                  >
                    2x
                  </Button>
                  <Button
                    type="button"
                    variant="outline"
                    size="sm"
                    disabled={isDealing}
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
              </div>

              {/* Quick Chip Buttons */}
              <div className="space-y-2 lg:col-span-4">
                <span className="block text-xs font-medium uppercase tracking-wider text-white/80">
                  Quick Chips
                </span>
                <div className="grid grid-cols-4 gap-2">
                  {QUICK_CHIPS.map((chip) => (
                    <button
                      key={chip.value}
                      type="button"
                      disabled={isDealing}
                      onClick={() => applyBetAmount(chip.value)}
                      className="flex items-center justify-center gap-1.5 rounded-lg border border-gold/25 bg-felt-dark/80 px-2 py-2 text-xs font-mono text-white transition hover:border-gold/60 hover:bg-gold/15 disabled:opacity-50"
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

              {/* Deal / New Round CTA */}
              <div className="lg:col-span-3">
                <Button
                  type="submit"
                  size="lg"
                  disabled={isDealing}
                  className="w-full bg-gold font-semibold text-felt-dark shadow-lg hover:bg-gold-light disabled:opacity-50"
                >
                  {isDealing
                    ? 'Dealing...'
                    : isCompleted
                      ? 'NEW ROUND'
                      : 'DEAL / NEW ROUND'}
                </Button>
              </div>
            </form>
          )}
        </CardContent>
      </Card>
      </motion.div>

      {/* Paginated Blackjack History Table */}
      <Card className="border-gold/30 bg-felt/85 text-white shadow-2xl backdrop-blur-sm">
        <CardHeader className="flex flex-row items-center justify-between space-y-0">
          <div>
            <CardTitle className="font-heading text-xl text-gold">
              Recent Blackjack Rounds
            </CardTitle>
            <CardDescription className="text-white/70">
              Your latest provably fair Blackjack hands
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
                <TableHead className="text-gold/80">Outcome</TableHead>
                <TableHead className="text-gold/80">Bet</TableHead>
                <TableHead className="text-gold/80">Payout</TableHead>
                <TableHead className="text-gold/80">Score (P vs D)</TableHead>
                <TableHead className="text-right text-gold/80">
                  Fairness
                </TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {history.length === 0 ? (
                <TableRow className="border-gold/15 hover:bg-transparent">
                  <TableCell
                    colSpan={6}
                    className="py-8 text-center text-white/60"
                  >
                    {historyLoading
                      ? 'Loading Blackjack history...'
                      : 'No Blackjack rounds yet. Deal your first hand above!'}
                  </TableCell>
                </TableRow>
              ) : (
                history.map((item) => {
                  const meta = getOutcomeMeta(item.outcome);
                  const betVal = Number(item.totalBet ?? item.initialBet ?? 0);
                  const payoutVal = Number(item.payout ?? 0);
                  return (
                    <TableRow
                      key={item.roundId}
                      className="border-gold/15 hover:bg-felt-dark/40"
                    >
                      <TableCell>
                        <img
                          src="/chips/chip-100.png"
                          alt="Bet chip"
                          className="h-5 w-5 object-contain"
                        />
                      </TableCell>
                      <TableCell>
                        <Badge className={meta.badgeClass}>
                          {item.outcome ? meta.label : 'IN PROGRESS'}
                        </Badge>
                      </TableCell>
                      <TableCell className="font-mono text-xs">
                        {betVal.toFixed(4)}
                      </TableCell>
                      <TableCell className="font-mono text-xs text-gold-light">
                        {payoutVal.toFixed(4)}
                      </TableCell>
                      <TableCell className="font-mono text-xs">
                        {item.playerScore} vs {item.dealerScore}
                      </TableCell>
                      <TableCell className="text-right">
                        <Link
                          to={`/fairness?type=BLACKJACK&serverSeedHash=${encodeURIComponent(item.serverSeedHash || '')}&clientSeed=${encodeURIComponent(item.clientSeed || '')}&nonce=${item.nonce ?? 0}`}
                          className="inline-flex items-center gap-1 font-mono text-xs text-gold-light hover:underline"
                        >
                          <ShieldCheck className="h-3.5 w-3.5" />
                          #{item.nonce ?? 0}
                        </Link>
                      </TableCell>
                    </TableRow>
                  );
                })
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

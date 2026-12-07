import { useCallback, useEffect, useState } from 'react';
import { useSearchParams } from 'react-router';
import { Controller, useForm } from 'react-hook-form';
import { zodResolver } from '@hookform/resolvers/zod';
import { z } from 'zod';
import { toast } from 'sonner';
import {
  Check,
  CheckCircle2,
  ChevronDown,
  ChevronUp,
  Copy,
  Dices,
  HelpCircle,
  KeyRound,
  RefreshCw,
  ShieldCheck,
  Spade,
  Sparkles,
  XCircle,
} from 'lucide-react';
import { Card as PlayingCard } from '@/components/Card';
import {
  extractApiError,
  getActiveSeed,
  rotateSeed,
  updateClientSeed,
  verifyFairness,
} from '@/lib/api';
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from '@/components/ui/card';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { Badge } from '@/components/ui/badge';

const REVEALED_SEED_STORAGE_KEY = 'casino_last_revealed_seed';

const RANK_MAP = {
  2: 'TWO',
  3: 'THREE',
  4: 'FOUR',
  5: 'FIVE',
  6: 'SIX',
  7: 'SEVEN',
  8: 'EIGHT',
  9: 'NINE',
  T: 'TEN',
  J: 'JACK',
  Q: 'QUEEN',
  K: 'KING',
  A: 'ACE',
};

const SUIT_MAP = {
  C: 'CLUBS',
  D: 'DIAMONDS',
  H: 'HEARTS',
  S: 'SPADES',
};

function parseCardCode(code) {
  if (!code || typeof code !== 'string' || code.length < 2) {
    return { code: code || '??', rank: null, suit: null, hidden: true };
  }
  const trimmed = code.trim().toUpperCase();
  const rank = RANK_MAP[trimmed[0]] || null;
  const suit = SUIT_MAP[trimmed[1]] || null;
  if (!rank || !suit) {
    return { code: trimmed, rank: null, suit: null, hidden: true };
  }
  return { code: trimmed, rank, suit, hidden: false };
}

function loadStoredRevealedSeed() {
  try {
    const raw = sessionStorage.getItem(REVEALED_SEED_STORAGE_KEY);
    return raw ? JSON.parse(raw) : null;
  } catch {
    return null;
  }
}

function saveStoredRevealedSeed(seed) {
  try {
    if (seed) {
      sessionStorage.setItem(REVEALED_SEED_STORAGE_KEY, JSON.stringify(seed));
    } else {
      sessionStorage.removeItem(REVEALED_SEED_STORAGE_KEY);
    }
  } catch {
    // Ignore storage quota or private browsing errors
  }
}

const clientSeedSchema = z.object({
  clientSeed: z
    .string()
    .trim()
    .min(1, 'Client seed is required')
    .max(64, 'Client seed must be at most 64 characters'),
});

const verifierSchema = z.object({
  serverSeed: z
    .string()
    .trim()
    .min(1, 'Server seed is required')
    .regex(/^[0-9a-fA-F]+$/, 'Server seed must be a valid hex string'),
  clientSeed: z
    .string()
    .trim()
    .min(1, 'Client seed is required')
    .max(64, 'Client seed must be at most 64 characters'),
  nonce: z.coerce
    .number({ invalid_type_error: 'Enter a valid nonce' })
    .int('Nonce must be an integer')
    .min(0, 'Nonce must be 0 or greater'),
  gameType: z.enum(['DICE', 'BLACKJACK']),
});

function CopyButton({ value, label = 'Value' }) {
  const [copied, setCopied] = useState(false);

  const handleCopy = async () => {
    if (!value) return;
    try {
      await navigator.clipboard.writeText(String(value));
      setCopied(true);
      toast.success(`${label} copied to clipboard`);
      setTimeout(() => setCopied(false), 1500);
    } catch {
      toast.error('Failed to copy to clipboard');
    }
  };

  return (
    <Button
      type="button"
      variant="ghost"
      size="icon"
      onClick={handleCopy}
      disabled={!value}
      title={`Copy ${label}`}
      className="h-7 w-7 shrink-0 text-gray-400 hover:bg-emerald-900/60 hover:text-amber-300"
    >
      {copied ? (
        <Check className="h-3.5 w-3.5 text-emerald-400" />
      ) : (
        <Copy className="h-3.5 w-3.5" />
      )}
    </Button>
  );
}

export default function FairnessPage() {
  const [searchParams] = useSearchParams();

  const initialTypeParam = searchParams.get('type')?.toUpperCase();
  const initialGameType =
    initialTypeParam === 'BLACKJACK' ? 'BLACKJACK' : 'DICE';
  const initialClientSeedParam = searchParams.get('clientSeed') || '';
  const initialHashParam = searchParams.get('serverSeedHash') || '';
  const rawNonceParam = searchParams.get('nonce');
  const parsedNonceParam =
    rawNonceParam !== null &&
    rawNonceParam !== '' &&
    !Number.isNaN(Number(rawNonceParam)) &&
    Number(rawNonceParam) >= 0
      ? Math.floor(Number(rawNonceParam))
      : 0;

  const [activeSeed, setActiveSeed] = useState(null);
  const [seedLoading, setSeedLoading] = useState(true);
  const [isRotating, setIsRotating] = useState(false);
  const [revealedSeed, setRevealedSeed] = useState(() =>
    loadStoredRevealedSeed()
  );

  const [expectedHash, setExpectedHash] = useState(initialHashParam);
  const [verificationResult, setVerificationResult] = useState(null);
  const [isVerifying, setIsVerifying] = useState(false);
  const [showFullDeck, setShowFullDeck] = useState(false);
  const [accordionOpen, setAccordionOpen] = useState(false);

  const clientSeedForm = useForm({
    resolver: zodResolver(clientSeedSchema),
    defaultValues: {
      clientSeed: '',
    },
  });

  const verifierForm = useForm({
    resolver: zodResolver(verifierSchema),
    defaultValues: {
      serverSeed: '',
      clientSeed: initialClientSeedParam,
      nonce: parsedNonceParam,
      gameType: initialGameType,
    },
  });

  const fetchActiveSeed = useCallback(async () => {
    setSeedLoading(true);
    try {
      const data = await getActiveSeed();
      setActiveSeed(data);
      clientSeedForm.reset({ clientSeed: data?.clientSeed || '' });
    } catch (err) {
      toast.error(extractApiError(err));
    } finally {
      setSeedLoading(false);
    }
  }, [clientSeedForm]);

  useEffect(() => {
    fetchActiveSeed();
  }, [fetchActiveSeed]);

  // Sync URL query params if user navigates with new query params
  useEffect(() => {
    const typeParam = searchParams.get('type')?.toUpperCase();
    const clientParam = searchParams.get('clientSeed');
    const hashParam = searchParams.get('serverSeedHash');
    const nonceParam = searchParams.get('nonce');

    if (typeParam === 'DICE' || typeParam === 'BLACKJACK') {
      verifierForm.setValue('gameType', typeParam);
    }
    if (clientParam !== null) {
      verifierForm.setValue('clientSeed', clientParam);
    }
    if (hashParam !== null) {
      setExpectedHash(hashParam);
    }
    if (
      nonceParam !== null &&
      nonceParam !== '' &&
      !Number.isNaN(Number(nonceParam)) &&
      Number(nonceParam) >= 0
    ) {
      verifierForm.setValue('nonce', Math.floor(Number(nonceParam)));
    }
  }, [searchParams, verifierForm]);

  const handleUpdateClientSeed = async (values) => {
    try {
      const updated = await updateClientSeed(values.clientSeed);
      setActiveSeed(updated);
      clientSeedForm.reset({ clientSeed: updated?.clientSeed || values.clientSeed });
      toast.success('Client seed updated');
    } catch (err) {
      toast.error(extractApiError(err));
    }
  };

  const handleRotateSeed = async () => {
    setIsRotating(true);
    try {
      const result = await rotateSeed({});
      if (result?.activeSeed) {
        setActiveSeed(result.activeSeed);
        clientSeedForm.reset({
          clientSeed: result.activeSeed.clientSeed || '',
        });
      }
      if (result?.revealedSeed) {
        setRevealedSeed(result.revealedSeed);
        saveStoredRevealedSeed(result.revealedSeed);
      }
      toast.success('Seed pair rotated — previous server seed revealed');
    } catch (err) {
      toast.error(extractApiError(err));
    } finally {
      setIsRotating(false);
    }
  };

  const handleUseInVerifier = () => {
    if (!revealedSeed?.serverSeed) return;
    verifierForm.setValue('serverSeed', revealedSeed.serverSeed, {
      shouldValidate: true,
    });
    // Preserve URL-linked clientSeed/nonce if the revealed seed matches the linked hash
    const matchesLinkedHash =
      expectedHash &&
      revealedSeed.serverSeedHash &&
      expectedHash.toLowerCase() === revealedSeed.serverSeedHash.toLowerCase();

    if (!matchesLinkedHash) {
      if (revealedSeed.clientSeed) {
        verifierForm.setValue('clientSeed', revealedSeed.clientSeed, {
          shouldValidate: true,
        });
      }
      const lastUsedNonce =
        typeof revealedSeed.nonce === 'number' && revealedSeed.nonce > 0
          ? revealedSeed.nonce - 1
          : 0;
      verifierForm.setValue('nonce', lastUsedNonce, {
        shouldValidate: true,
      });
      if (revealedSeed.serverSeedHash) {
        setExpectedHash(revealedSeed.serverSeedHash);
      }
    }
    toast.success('Revealed seed loaded into verifier');
  };

  const handleVerify = async (values) => {
    setIsVerifying(true);
    setShowFullDeck(false);
    try {
      const data = await verifyFairness({
        gameType: values.gameType,
        serverSeed: values.serverSeed.trim(),
        clientSeed: values.clientSeed.trim(),
        nonce: values.nonce,
      });
      setVerificationResult(data);
      toast.success('Outcome verified');
    } catch (err) {
      toast.error(extractApiError(err));
    } finally {
      setIsVerifying(false);
    }
  };

  const hashMatchesExpected =
    verificationResult?.serverSeedHash && expectedHash
      ? verificationResult.serverSeedHash.toLowerCase() ===
        expectedHash.toLowerCase()
      : null;

  const verifiedDeck = Array.isArray(verificationResult?.deck)
    ? verificationResult.deck.map(parseCardCode)
    : [];

  return (
    <div className="mx-auto max-w-6xl space-y-6 px-4 py-6">
      {/* Header */}
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="flex items-center gap-2.5 font-heading text-2xl font-bold text-amber-400 sm:text-3xl">
            <ShieldCheck className="h-7 w-7 text-amber-400" />
            Provably Fair
          </h1>
          <p className="mt-1 text-sm text-emerald-100/75">
            Inspect your active seed commitment, rotate seeds to reveal secrets,
            and independently verify any Dice or Blackjack outcome.
          </p>
        </div>
        <Badge className="border border-amber-500/40 bg-amber-500/15 px-3 py-1 font-mono text-xs text-amber-300">
          HMAC-SHA256
        </Badge>
      </div>

      {/* Main 2-column grid */}
      <div className="grid grid-cols-1 gap-6 lg:grid-cols-12">
        {/* Left: Active Seed Pair Card */}
        <Card className="border-amber-500/25 bg-emerald-950/75 text-gray-100 shadow-xl backdrop-blur-sm lg:col-span-5">
          <CardHeader className="border-b border-emerald-800/60 pb-4">
            <div className="flex items-center justify-between gap-2">
              <CardTitle className="flex items-center gap-2 font-heading text-lg text-amber-300">
                <KeyRound className="h-5 w-5 text-amber-400" />
                Active Seed Pair
              </CardTitle>
              <Button
                type="button"
                variant="ghost"
                size="icon"
                onClick={fetchActiveSeed}
                disabled={seedLoading}
                title="Refresh active seed"
                className="h-8 w-8 text-emerald-300 hover:bg-emerald-900/60 hover:text-amber-300"
              >
                <RefreshCw
                  className={`h-4 w-4 ${seedLoading ? 'animate-spin' : ''}`}
                />
              </Button>
            </div>
            <CardDescription className="text-emerald-200/70">
              Your active server seed is committed via SHA-256 before any bet
              is placed.
            </CardDescription>
          </CardHeader>

          <CardContent className="space-y-5 pt-5">
            {/* Active Server Seed Hash */}
            <div className="space-y-1.5">
              <div className="flex items-center justify-between">
                <span className="text-xs font-medium uppercase tracking-wider text-emerald-300/80">
                  Active Server Seed Hash
                </span>
                <CopyButton
                  value={activeSeed?.serverSeedHash}
                  label="Server seed hash"
                />
              </div>
              <div className="rounded-md border border-emerald-800/70 bg-black/35 px-3 py-2 font-mono text-xs break-all text-emerald-100">
                {seedLoading
                  ? 'Loading...'
                  : activeSeed?.serverSeedHash || '—'}
              </div>
            </div>

            {/* Active Client Seed & Nonce */}
            <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
              <div className="space-y-1.5 sm:col-span-2">
                <div className="flex items-center justify-between">
                  <span className="text-xs font-medium uppercase tracking-wider text-emerald-300/80">
                    Active Client Seed
                  </span>
                  <CopyButton
                    value={activeSeed?.clientSeed}
                    label="Client seed"
                  />
                </div>
                <div className="rounded-md border border-emerald-800/70 bg-black/35 px-3 py-2 font-mono text-xs break-all text-emerald-100">
                  {seedLoading ? 'Loading...' : activeSeed?.clientSeed || '—'}
                </div>
              </div>

              <div className="space-y-1.5">
                <div className="flex items-center justify-between">
                  <span className="text-xs font-medium uppercase tracking-wider text-emerald-300/80">
                    Nonce
                  </span>
                  <CopyButton
                    value={
                      activeSeed?.nonce !== undefined &&
                      activeSeed?.nonce !== null
                        ? String(activeSeed.nonce)
                        : ''
                    }
                    label="Nonce"
                  />
                </div>
                <div className="rounded-md border border-emerald-800/70 bg-black/35 px-3 py-2 font-mono text-sm font-semibold text-amber-300">
                  {seedLoading
                    ? '...'
                    : activeSeed?.nonce !== undefined &&
                        activeSeed?.nonce !== null
                      ? activeSeed.nonce
                      : '0'}
                </div>
              </div>
            </div>

            {/* Update Client Seed Form */}
            <form
              onSubmit={clientSeedForm.handleSubmit(handleUpdateClientSeed)}
              className="space-y-2.5 border-t border-emerald-800/60 pt-4"
            >
              <label
                htmlFor="update-client-seed"
                className="block text-xs font-medium uppercase tracking-wider text-emerald-300/80"
              >
                Update Client Seed
              </label>
              <div className="flex gap-2">
                <Input
                  id="update-client-seed"
                  placeholder="Enter custom client seed (max 64 chars)"
                  className="border-emerald-700/70 bg-black/40 font-mono text-xs text-gray-100 placeholder:text-gray-500 focus-visible:border-amber-400 focus-visible:ring-amber-400/30"
                  {...clientSeedForm.register('clientSeed')}
                />
                <Button
                  type="submit"
                  disabled={clientSeedForm.formState.isSubmitting || seedLoading}
                  className="shrink-0 bg-emerald-700 font-medium text-white hover:bg-emerald-600"
                >
                  {clientSeedForm.formState.isSubmitting ? 'Saving...' : 'Save'}
                </Button>
              </div>
              {clientSeedForm.formState.errors.clientSeed && (
                <p className="text-xs text-red-400">
                  {clientSeedForm.formState.errors.clientSeed.message}
                </p>
              )}
            </form>

            {/* Rotate Seed Pair */}
            <div className="space-y-3 border-t border-emerald-800/60 pt-4">
              <div className="flex items-center justify-between gap-3">
                <div className="text-xs text-emerald-200/75">
                  Rotate to reveal your current server seed and start a fresh
                  seed pair at nonce <span className="font-mono">0</span>.
                </div>
                <Button
                  type="button"
                  onClick={handleRotateSeed}
                  disabled={isRotating || seedLoading}
                  className="shrink-0 bg-amber-500 font-semibold text-emerald-950 hover:bg-amber-400"
                >
                  <RefreshCw
                    className={`mr-1.5 h-4 w-4 ${isRotating ? 'animate-spin' : ''}`}
                  />
                  {isRotating ? 'Rotating...' : 'Rotate Seed'}
                </Button>
              </div>

              {/* Most Recently Revealed Seed */}
              {revealedSeed?.serverSeed && (
                <div className="space-y-2.5 rounded-lg border border-amber-500/35 bg-amber-500/10 p-3.5">
                  <div className="flex items-center justify-between gap-2">
                    <span className="flex items-center gap-1.5 text-xs font-semibold uppercase tracking-wider text-amber-300">
                      <Sparkles className="h-3.5 w-3.5" />
                      Last Revealed Server Seed
                    </span>
                    <Button
                      type="button"
                      size="sm"
                      onClick={handleUseInVerifier}
                      className="h-7 bg-amber-500 px-2.5 text-xs font-semibold text-emerald-950 hover:bg-amber-400"
                    >
                      Use in Verifier
                    </Button>
                  </div>

                  <div className="space-y-1">
                    <div className="flex items-center justify-between text-[11px] text-emerald-200/75">
                      <span>Plaintext Server Seed</span>
                      <CopyButton
                        value={revealedSeed.serverSeed}
                        label="Revealed server seed"
                      />
                    </div>
                    <div className="rounded border border-amber-500/25 bg-black/45 px-2.5 py-1.5 font-mono text-xs break-all text-amber-200">
                      {revealedSeed.serverSeed}
                    </div>
                  </div>

                  <div className="space-y-1">
                    <div className="flex items-center justify-between text-[11px] text-emerald-200/75">
                      <span>Server Seed Hash</span>
                      <CopyButton
                        value={revealedSeed.serverSeedHash}
                        label="Revealed server seed hash"
                      />
                    </div>
                    <div className="rounded border border-emerald-800/70 bg-black/35 px-2.5 py-1.5 font-mono text-[11px] break-all text-gray-300">
                      {revealedSeed.serverSeedHash}
                    </div>
                  </div>
                </div>
              )}
            </div>
          </CardContent>
        </Card>

        {/* Right: Provably Fair Verifier Card */}
        <Card className="border-amber-500/25 bg-emerald-950/75 text-gray-100 shadow-xl backdrop-blur-sm lg:col-span-7">
          <CardHeader className="border-b border-emerald-800/60 pb-4">
            <CardTitle className="flex items-center gap-2 font-heading text-lg text-amber-300">
              <ShieldCheck className="h-5 w-5 text-amber-400" />
              Provably Fair Verifier
            </CardTitle>
            <CardDescription className="text-emerald-200/70">
              Enter a revealed server seed, client seed, and nonce to
              recompute and verify the exact game outcome.
            </CardDescription>
          </CardHeader>

          <CardContent className="space-y-5 pt-5">
            {expectedHash && (
              <div className="rounded-md border border-emerald-700/60 bg-black/30 px-3 py-2 text-xs">
                <div className="flex items-center justify-between">
                  <span className="font-medium text-emerald-300">
                    Expected Server Seed Hash (from bet)
                  </span>
                  <CopyButton
                    value={expectedHash}
                    label="Expected server seed hash"
                  />
                </div>
                <p className="mt-1 font-mono text-[11px] break-all text-gray-300">
                  {expectedHash}
                </p>
              </div>
            )}

            <form
              onSubmit={verifierForm.handleSubmit(handleVerify)}
              className="space-y-4"
            >
              {/* Game Type Toggle */}
              <div className="space-y-1.5">
                <span className="block text-xs font-medium uppercase tracking-wider text-emerald-300/80">
                  Game Type
                </span>
                <Controller
                  name="gameType"
                  control={verifierForm.control}
                  render={({ field }) => (
                    <div className="grid grid-cols-2 gap-2">
                      <button
                        type="button"
                        onClick={() => field.onChange('DICE')}
                        className={`flex items-center justify-center gap-2 rounded-md border px-3 py-2 text-sm font-medium transition ${
                          field.value === 'DICE'
                            ? 'border-amber-400 bg-amber-500/20 text-amber-300'
                            : 'border-emerald-800 bg-black/30 text-gray-300 hover:border-emerald-600'
                        }`}
                      >
                        <Dices className="h-4 w-4" />
                        Dice
                      </button>
                      <button
                        type="button"
                        onClick={() => field.onChange('BLACKJACK')}
                        className={`flex items-center justify-center gap-2 rounded-md border px-3 py-2 text-sm font-medium transition ${
                          field.value === 'BLACKJACK'
                            ? 'border-amber-400 bg-amber-500/20 text-amber-300'
                            : 'border-emerald-800 bg-black/30 text-gray-300 hover:border-emerald-600'
                        }`}
                      >
                        <Spade className="h-4 w-4" />
                        Blackjack
                      </button>
                    </div>
                  )}
                />
              </div>

              {/* Server Seed */}
              <div className="space-y-1.5">
                <label
                  htmlFor="verify-server-seed"
                  className="block text-xs font-medium uppercase tracking-wider text-emerald-300/80"
                >
                  Revealed Server Seed (Hex)
                </label>
                <Input
                  id="verify-server-seed"
                  placeholder="64-character hex server seed (rotate active seed to reveal)"
                  className="border-emerald-700/70 bg-black/40 font-mono text-xs text-gray-100 placeholder:text-gray-500 focus-visible:border-amber-400 focus-visible:ring-amber-400/30"
                  {...verifierForm.register('serverSeed')}
                />
                {verifierForm.formState.errors.serverSeed && (
                  <p className="text-xs text-red-400">
                    {verifierForm.formState.errors.serverSeed.message}
                  </p>
                )}
              </div>

              {/* Client Seed & Nonce */}
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
                <div className="space-y-1.5 sm:col-span-2">
                  <label
                    htmlFor="verify-client-seed"
                    className="block text-xs font-medium uppercase tracking-wider text-emerald-300/80"
                  >
                    Client Seed
                  </label>
                  <Input
                    id="verify-client-seed"
                    placeholder="Client seed used for the bet"
                    className="border-emerald-700/70 bg-black/40 font-mono text-xs text-gray-100 placeholder:text-gray-500 focus-visible:border-amber-400 focus-visible:ring-amber-400/30"
                    {...verifierForm.register('clientSeed')}
                  />
                  {verifierForm.formState.errors.clientSeed && (
                    <p className="text-xs text-red-400">
                      {verifierForm.formState.errors.clientSeed.message}
                    </p>
                  )}
                </div>

                <div className="space-y-1.5">
                  <label
                    htmlFor="verify-nonce"
                    className="block text-xs font-medium uppercase tracking-wider text-emerald-300/80"
                  >
                    Nonce
                  </label>
                  <Input
                    id="verify-nonce"
                    type="number"
                    min={0}
                    step={1}
                    className="border-emerald-700/70 bg-black/40 font-mono text-xs text-gray-100 focus-visible:border-amber-400 focus-visible:ring-amber-400/30"
                    {...verifierForm.register('nonce')}
                  />
                  {verifierForm.formState.errors.nonce && (
                    <p className="text-xs text-red-400">
                      {verifierForm.formState.errors.nonce.message}
                    </p>
                  )}
                </div>
              </div>

              <Button
                type="submit"
                disabled={isVerifying}
                className="w-full bg-amber-500 font-semibold text-emerald-950 hover:bg-amber-400"
              >
                {isVerifying ? 'Verifying...' : 'Verify Outcome'}
              </Button>
            </form>

            {/* Verification Output */}
            {verificationResult && (
              <div className="space-y-4 rounded-lg border border-emerald-700/70 bg-black/35 p-4">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <span className="text-sm font-semibold text-amber-300">
                    Verification Result ({verificationResult.gameType})
                  </span>
                  {hashMatchesExpected !== null &&
                    (hashMatchesExpected ? (
                      <Badge className="gap-1 bg-emerald-600/25 text-emerald-300 border border-emerald-500/40">
                        <CheckCircle2 className="h-3.5 w-3.5" />
                        Server Seed Hash Matches
                      </Badge>
                    ) : (
                      <Badge className="gap-1 bg-red-600/25 text-red-300 border border-red-500/40">
                        <XCircle className="h-3.5 w-3.5" />
                        Hash Mismatch
                      </Badge>
                    ))}
                </div>

                {/* Dice Roll Result */}
                {verificationResult.gameType === 'DICE' &&
                  verificationResult.rollResult !== null &&
                  verificationResult.rollResult !== undefined && (
                    <div className="flex items-center justify-between rounded-md border border-amber-500/35 bg-amber-500/10 px-4 py-3">
                      <span className="text-xs font-medium uppercase tracking-wider text-amber-200/80">
                        Verified Dice Roll
                      </span>
                      <span className="font-mono text-2xl font-bold text-amber-300">
                        {Number(verificationResult.rollResult).toFixed(2)}
                      </span>
                    </div>
                  )}

                {/* Blackjack Verified Deck */}
                {verificationResult.gameType === 'BLACKJACK' &&
                  verifiedDeck.length > 0 && (
                    <div className="space-y-3">
                      <div className="flex items-center justify-between">
                        <span className="text-xs font-medium uppercase tracking-wider text-emerald-300/85">
                          Verified Deck Order (Initial Deal: Cards 1–4)
                        </span>
                        <Button
                          type="button"
                          variant="ghost"
                          size="sm"
                          onClick={() => setShowFullDeck((prev) => !prev)}
                          className="h-7 px-2 text-xs text-amber-300 hover:bg-emerald-900/60"
                        >
                          {showFullDeck
                            ? 'Show Top 8 Cards'
                            : `Show All ${verifiedDeck.length} Cards`}
                        </Button>
                      </div>

                      <div className="flex flex-wrap gap-2.5">
                        {(showFullDeck
                          ? verifiedDeck
                          : verifiedDeck.slice(0, 8)
                        ).map((card, idx) => (
                          <div
                            key={`${card.code}-${idx}`}
                            className="flex flex-col items-center gap-1"
                          >
                            <PlayingCard card={card} index={idx} compact />
                            <span className="font-mono text-[10px] text-emerald-200/75">
                              #{idx + 1} · {card.code}
                            </span>
                          </div>
                        ))}
                      </div>
                    </div>
                  )}

                {/* Computed Server Seed Hash & HMAC Hex */}
                <div className="space-y-3 border-t border-emerald-800/60 pt-3">
                  <div className="space-y-1">
                    <div className="flex items-center justify-between text-xs text-emerald-300/80">
                      <span>Computed Server Seed Hash (SHA-256)</span>
                      <CopyButton
                        value={verificationResult.serverSeedHash}
                        label="Computed server seed hash"
                      />
                    </div>
                    <div className="rounded border border-emerald-800/70 bg-black/40 px-2.5 py-1.5 font-mono text-xs break-all text-emerald-100">
                      {verificationResult.serverSeedHash}
                    </div>
                  </div>

                  <div className="space-y-1">
                    <div className="flex items-center justify-between text-xs text-emerald-300/80">
                      <span>HMAC-SHA256 Digest</span>
                      <CopyButton
                        value={verificationResult.hmacHex}
                        label="HMAC hex"
                      />
                    </div>
                    <div className="rounded border border-emerald-800/70 bg-black/40 px-2.5 py-1.5 font-mono text-xs break-all text-emerald-100">
                      {verificationResult.hmacHex}
                    </div>
                  </div>
                </div>
              </div>
            )}
          </CardContent>
        </Card>
      </div>

      {/* How It Works Accordion */}
      <Card className="border-amber-500/20 bg-emerald-950/65 text-gray-100 backdrop-blur-sm">
        <button
          type="button"
          onClick={() => setAccordionOpen((prev) => !prev)}
          className="flex w-full items-center justify-between px-6 py-4 text-left transition hover:bg-emerald-900/30"
        >
          <span className="flex items-center gap-2 font-heading text-base font-semibold text-amber-300">
            <HelpCircle className="h-5 w-5 text-amber-400" />
            How Provably Fair Works
          </span>
          {accordionOpen ? (
            <ChevronUp className="h-5 w-5 text-emerald-300" />
          ) : (
            <ChevronDown className="h-5 w-5 text-emerald-300" />
          )}
        </button>

        {accordionOpen && (
          <CardContent className="space-y-3 border-t border-emerald-800/60 pt-4 text-sm text-emerald-100/85">
            <p>
              1. <strong>Cryptographic Commitment:</strong> Before you place a
              bet, the server generates a random 256-bit{' '}
              <code className="rounded bg-black/40 px-1.5 py-0.5 font-mono text-xs text-amber-300">
                serverSeed
              </code>{' '}
              and publishes its SHA-256 hash{' '}
              <code className="rounded bg-black/40 px-1.5 py-0.5 font-mono text-xs text-amber-300">
                SHA256(serverSeed)
              </code>
              . Because SHA-256 is one-way, the server cannot alter the seed
              afterwards without changing the hash.
            </p>
            <p>
              2. <strong>HMAC-SHA256 Outcome Derivation:</strong> Every bet
              increments your{' '}
              <code className="rounded bg-black/40 px-1.5 py-0.5 font-mono text-xs text-amber-300">
                nonce
              </code>{' '}
              and computes{' '}
              <code className="rounded bg-black/40 px-1.5 py-0.5 font-mono text-xs text-amber-300">
                HMAC-SHA256(serverSeed, clientSeed:nonce)
              </code>
              .
            </p>
            <ul className="list-disc space-y-1.5 pl-5 text-emerald-100/80">
              <li>
                <strong>Dice:</strong> Converts the first 4 bytes of the HMAC
                digest into a deterministic roll in{' '}
                <code className="rounded bg-black/40 px-1.5 py-0.5 font-mono text-xs text-amber-300">
                  0.00–99.99
                </code>
                .
              </li>
              <li>
                <strong>Blackjack:</strong> Uses cursor-indexed{' '}
                <code className="rounded bg-black/40 px-1.5 py-0.5 font-mono text-xs text-amber-300">
                  HMAC-SHA256(serverSeed, clientSeed:nonce:cursor)
                </code>{' '}
                to drive a deterministic 52-card Fisher-Yates shuffle.
              </li>
            </ul>
            <p>
              3. <strong>Independent Verification:</strong> Click{' '}
              <strong>Rotate Seed</strong> at any time to reveal the plaintext{' '}
              <code className="rounded bg-black/40 px-1.5 py-0.5 font-mono text-xs text-amber-300">
                serverSeed
              </code>{' '}
              and verify any past bet in the verifier above.
            </p>
          </CardContent>
        )}
      </Card>
    </div>
  );
}

import { useCallback, useEffect, useState } from 'react';
import {
  Activity,
  Award,
  BarChart3,
  ChevronLeft,
  ChevronRight,
  Coins,
  FileText,
  Percent,
  RefreshCw,
  ShieldAlert,
  TrendingDown,
  TrendingUp,
  Trophy,
} from 'lucide-react';
import {
  extractApiError,
  getAuditTrail,
  getLeaderboard,
  getMyStats,
} from '@/lib/api';
import { useCasinoStore } from '@/store/useCasinoStore';
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from '@/components/ui/card';
import { Button } from '@/components/ui/button';
import { Badge } from '@/components/ui/badge';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table';

const AUDIT_PAGE_SIZE = 20;
const LEADERBOARD_LIMIT = 10;

function formatCredits(value) {
  const num = Number(value ?? 0);
  if (!Number.isFinite(num)) return '0.00';
  return num.toLocaleString(undefined, {
    minimumFractionDigits: 2,
    maximumFractionDigits: 4,
  });
}

function formatSignedCredits(value) {
  const num = Number(value ?? 0);
  if (!Number.isFinite(num)) return '0.00';
  const formatted = Math.abs(num).toLocaleString(undefined, {
    minimumFractionDigits: 2,
    maximumFractionDigits: 4,
  });
  if (num > 0) return `+${formatted}`;
  if (num < 0) return `-${formatted}`;
  return formatted;
}

function formatDateTime(isoString) {
  if (!isoString) return '—';
  const date = new Date(isoString);
  if (Number.isNaN(date.getTime())) return String(isoString);
  return date.toLocaleString(undefined, {
    month: 'short',
    day: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
  });
}

function shortUuid(uuid) {
  if (!uuid || typeof uuid !== 'string') return '—';
  if (uuid.length <= 13) return uuid;
  return `${uuid.slice(0, 8)}…${uuid.slice(-4)}`;
}

function getEventBadgeClass(eventType) {
  const upper = String(eventType || '').toUpperCase();
  if (upper.includes('WIN') || upper.includes('PAYOUT') || upper.includes('SETTLED')) {
    return 'border-win/40 bg-win/15 text-win';
  }
  if (upper.includes('BET') || upper.includes('WAGER') || upper.includes('STARTED')) {
    return 'border-gold/40 bg-gold/15 text-gold-light';
  }
  if (upper.includes('FAIL') || upper.includes('BUST') || upper.includes('LOSS') || upper.includes('ERROR')) {
    return 'border-lose/40 bg-lose/15 text-lose';
  }
  return 'border-white/20 bg-white/10 text-white/85';
}

function summarizePayload(payloadJson) {
  if (!payloadJson) return '—';
  try {
    const parsed = JSON.parse(payloadJson);
    if (!parsed || typeof parsed !== 'object') return String(payloadJson);
    const entries = Object.entries(parsed).filter(
      ([, v]) => v !== null && v !== undefined && typeof v !== 'object'
    );
    if (entries.length === 0) return payloadJson;
    return entries
      .slice(0, 4)
      .map(([k, v]) => `${k}: ${v}`)
      .join(' · ');
  } catch {
    return String(payloadJson);
  }
}

function ErrorBanner({ message, onRetry }) {
  return (
    <div className="flex flex-wrap items-center justify-between gap-3 rounded-lg border border-lose/40 bg-red-950/60 px-4 py-3 text-sm text-red-100">
      <div className="flex items-center gap-2">
        <ShieldAlert className="h-4 w-4 shrink-0 text-lose" />
        <span>{message}</span>
      </div>
      {onRetry && (
        <Button
          size="sm"
          variant="outline"
          onClick={onRetry}
          className="border-red-400/40 bg-transparent text-red-100 hover:bg-red-900/40"
        >
          Retry
        </Button>
      )}
    </div>
  );
}

export default function StatsPage() {
  const storeAccountId = useCasinoStore((s) => s.accountId);

  const [activeTab, setActiveTab] = useState('leaderboard');

  // Stats state
  const [stats, setStats] = useState(null);
  const [statsLoading, setStatsLoading] = useState(true);
  const [statsError, setStatsError] = useState(null);

  // Leaderboard state
  const [leaderboardMetric, setLeaderboardMetric] = useState('NET_PROFIT');
  const [leaderboard, setLeaderboard] = useState([]);
  const [leaderboardLoading, setLeaderboardLoading] = useState(true);
  const [leaderboardError, setLeaderboardError] = useState(null);

  // Audit Trail state
  const [auditPage, setAuditPage] = useState(0);
  const [auditData, setAuditData] = useState(null);
  const [auditLoading, setAuditLoading] = useState(true);
  const [auditError, setAuditError] = useState(null);

  const [isRefreshingAll, setIsRefreshingAll] = useState(false);

  const fetchStats = useCallback(async () => {
    setStatsLoading(true);
    setStatsError(null);
    try {
      const data = await getMyStats();
      setStats(data);
    } catch (err) {
      setStatsError(extractApiError(err));
    } finally {
      setStatsLoading(false);
    }
  }, []);

  const fetchLeaderboard = useCallback(async (metric) => {
    setLeaderboardLoading(true);
    setLeaderboardError(null);
    try {
      const data = await getLeaderboard({
        metric,
        limit: LEADERBOARD_LIMIT,
      });
      setLeaderboard(Array.isArray(data) ? data : []);
    } catch (err) {
      setLeaderboardError(extractApiError(err));
    } finally {
      setLeaderboardLoading(false);
    }
  }, []);

  const fetchAudit = useCallback(async (page) => {
    setAuditLoading(true);
    setAuditError(null);
    try {
      const data = await getAuditTrail({
        page,
        size: AUDIT_PAGE_SIZE,
      });
      setAuditData(data);
    } catch (err) {
      setAuditError(extractApiError(err));
    } finally {
      setAuditLoading(false);
    }
  }, []);

  useEffect(() => {
    fetchStats();
  }, [fetchStats]);

  useEffect(() => {
    fetchLeaderboard(leaderboardMetric);
  }, [fetchLeaderboard, leaderboardMetric]);

  useEffect(() => {
    fetchAudit(auditPage);
  }, [fetchAudit, auditPage]);

  const handleRefreshAll = async () => {
    setIsRefreshingAll(true);
    await Promise.all([
      fetchStats(),
      fetchLeaderboard(leaderboardMetric),
      fetchAudit(auditPage),
    ]);
    setIsRefreshingAll(false);
  };

  const currentAccountId = storeAccountId || stats?.accountId || null;

  const totalBets = Number(stats?.totalBets ?? 0);
  const totalWins = Number(stats?.totalWins ?? 0);
  const winRate = totalBets > 0 ? (totalWins / totalBets) * 100 : 0;
  const netProfitNum = Number(stats?.netProfit ?? 0);
  const netProfitClass =
    netProfitNum > 0
      ? 'text-win'
      : netProfitNum < 0
        ? 'text-lose'
        : 'text-white';

  const auditEvents = auditData?.content ?? [];
  const totalAuditPages = auditData?.totalPages ?? 0;
  const isFirstAuditPage = auditData?.first ?? auditPage === 0;
  const isLastAuditPage =
    auditData?.last ?? (totalAuditPages === 0 || auditPage >= totalAuditPages - 1);

  return (
    <div className="space-y-6">
      {/* Page Header */}
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="font-heading text-3xl font-bold tracking-tight text-gold">
            Player Stats &amp; Ledger
          </h1>
          <p className="mt-1 text-sm text-white/70">
            Session wagering overview, global rankings, and immutable audit trail.
            {currentAccountId && (
              <span className="ml-2 font-mono text-xs text-gold/80">
                Account: {shortUuid(currentAccountId)}
              </span>
            )}
          </p>
        </div>

        <Button
          onClick={handleRefreshAll}
          disabled={isRefreshingAll || statsLoading || leaderboardLoading || auditLoading}
          variant="outline"
          className="border-gold/40 bg-felt-dark/70 text-gold hover:bg-gold/15 hover:text-gold-light"
        >
          <RefreshCw
            className={`mr-2 h-4 w-4 ${isRefreshingAll ? 'animate-spin' : ''}`}
          />
          Refresh
        </Button>
      </div>

      {/* Overview KPI Cards */}
      <section className="space-y-4">
        {statsError && <ErrorBanner message={statsError} onRetry={fetchStats} />}

        <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3">
          {/* Net Profit */}
          <Card className="border-gold/30 bg-felt/85 text-white shadow-xl backdrop-blur-sm">
            <CardHeader className="flex flex-row items-center justify-between pb-2">
              <CardDescription className="text-xs font-medium tracking-wider text-white/70 uppercase">
                Net Profit
              </CardDescription>
              {netProfitNum >= 0 ? (
                <TrendingUp className="h-4 w-4 text-win" />
              ) : (
                <TrendingDown className="h-4 w-4 text-lose" />
              )}
            </CardHeader>
            <CardContent>
              {statsLoading ? (
                <div className="h-8 w-32 animate-pulse rounded bg-white/10" />
              ) : (
                <div className={`font-mono text-2xl font-bold ${netProfitClass}`}>
                  {formatSignedCredits(stats?.netProfit)}
                </div>
              )}
              <p className="mt-1 text-xs text-white/55">
                Total payout minus total wagered
              </p>
            </CardContent>
          </Card>

          {/* Total Wagered */}
          <Card className="border-gold/25 bg-felt/85 text-white shadow-xl backdrop-blur-sm">
            <CardHeader className="flex flex-row items-center justify-between pb-2">
              <CardDescription className="text-xs font-medium tracking-wider text-white/70 uppercase">
                Total Wagered
              </CardDescription>
              <Coins className="h-4 w-4 text-gold" />
            </CardHeader>
            <CardContent>
              {statsLoading ? (
                <div className="h-8 w-32 animate-pulse rounded bg-white/10" />
              ) : (
                <div className="font-mono text-2xl font-bold text-white">
                  {formatCredits(stats?.totalWagered)}
                </div>
              )}
              <p className="mt-1 text-xs text-white/55">
                Cumulative credits staked
              </p>
            </CardContent>
          </Card>

          {/* Total Payout */}
          <Card className="border-gold/25 bg-felt/85 text-white shadow-xl backdrop-blur-sm">
            <CardHeader className="flex flex-row items-center justify-between pb-2">
              <CardDescription className="text-xs font-medium tracking-wider text-white/70 uppercase">
                Total Payout
              </CardDescription>
              <Award className="h-4 w-4 text-gold" />
            </CardHeader>
            <CardContent>
              {statsLoading ? (
                <div className="h-8 w-32 animate-pulse rounded bg-white/10" />
              ) : (
                <div className="font-mono text-2xl font-bold text-gold-light">
                  {formatCredits(stats?.totalPayout)}
                </div>
              )}
              <p className="mt-1 text-xs text-white/55">
                Biggest payout:{' '}
                <span className="font-mono text-white/80">
                  {formatCredits(stats?.biggestPayout)}
                </span>
              </p>
            </CardContent>
          </Card>

          {/* Total Bets */}
          <Card className="border-gold/25 bg-felt/85 text-white shadow-xl backdrop-blur-sm">
            <CardHeader className="flex flex-row items-center justify-between pb-2">
              <CardDescription className="text-xs font-medium tracking-wider text-white/70 uppercase">
                Total Bets
              </CardDescription>
              <Activity className="h-4 w-4 text-gold" />
            </CardHeader>
            <CardContent>
              {statsLoading ? (
                <div className="h-8 w-20 animate-pulse rounded bg-white/10" />
              ) : (
                <div className="font-mono text-2xl font-bold text-white">
                  {totalBets.toLocaleString()}
                </div>
              )}
              <p className="mt-1 text-xs text-white/55">
                Settled rounds across all games
              </p>
            </CardContent>
          </Card>

          {/* Total Wins */}
          <Card className="border-gold/25 bg-felt/85 text-white shadow-xl backdrop-blur-sm">
            <CardHeader className="flex flex-row items-center justify-between pb-2">
              <CardDescription className="text-xs font-medium tracking-wider text-white/70 uppercase">
                Total Wins
              </CardDescription>
              <Trophy className="h-4 w-4 text-win" />
            </CardHeader>
            <CardContent>
              {statsLoading ? (
                <div className="h-8 w-20 animate-pulse rounded bg-white/10" />
              ) : (
                <div className="font-mono text-2xl font-bold text-win">
                  {totalWins.toLocaleString()}
                </div>
              )}
              <p className="mt-1 text-xs text-white/55">
                Winning bets recorded
              </p>
            </CardContent>
          </Card>

          {/* Win Rate */}
          <Card className="border-gold/25 bg-felt/85 text-white shadow-xl backdrop-blur-sm">
            <CardHeader className="flex flex-row items-center justify-between pb-2">
              <CardDescription className="text-xs font-medium tracking-wider text-white/70 uppercase">
                Win Rate
              </CardDescription>
              <Percent className="h-4 w-4 text-gold" />
            </CardHeader>
            <CardContent>
              {statsLoading ? (
                <div className="h-8 w-24 animate-pulse rounded bg-white/10" />
              ) : (
                <div className="font-mono text-2xl font-bold text-white">
                  {winRate.toFixed(2)}%
                </div>
              )}
              <p className="mt-1 text-xs text-white/55">
                {totalWins.toLocaleString()} wins / {totalBets.toLocaleString()} bets
              </p>
            </CardContent>
          </Card>
        </div>

        {/* Per-game breakdown if available */}
        {!statsLoading && stats?.byGame?.length > 0 && (
          <Card className="border-gold/25 bg-felt/80 text-white shadow-xl backdrop-blur-sm">
            <CardHeader className="pb-3">
              <div className="flex items-center gap-2">
                <BarChart3 className="h-4 w-4 text-gold" />
                <CardTitle className="font-heading text-lg text-gold">
                  Breakdown by Game
                </CardTitle>
              </div>
            </CardHeader>
            <CardContent>
              <Table>
                <TableHeader>
                  <TableRow className="border-white/10 hover:bg-transparent">
                    <TableHead className="text-white/70">Game</TableHead>
                    <TableHead className="text-right text-white/70">Bets</TableHead>
                    <TableHead className="text-right text-white/70">Wins</TableHead>
                    <TableHead className="text-right text-white/70">Wagered</TableHead>
                    <TableHead className="text-right text-white/70">Payout</TableHead>
                    <TableHead className="text-right text-white/70">Net Profit</TableHead>
                    <TableHead className="text-right text-white/70">Biggest Payout</TableHead>
                    <TableHead className="text-right text-white/70">Last Played</TableHead>
                  </TableRow>
                </TableHeader>
                <TableBody>
                  {stats.byGame.map((game) => {
                    const gameNet = Number(game.netProfit ?? 0);
                    const gameNetClass =
                      gameNet > 0 ? 'text-win' : gameNet < 0 ? 'text-lose' : 'text-white';
                    return (
                      <TableRow
                        key={game.gameType}
                        className="border-white/10 hover:bg-white/5"
                      >
                        <TableCell className="font-medium">
                          <Badge
                            variant="outline"
                            className="border-gold/40 bg-gold/10 text-gold-light"
                          >
                            {game.gameType}
                          </Badge>
                        </TableCell>
                        <TableCell className="text-right font-mono">
                          {Number(game.totalBets ?? 0).toLocaleString()}
                        </TableCell>
                        <TableCell className="text-right font-mono">
                          {Number(game.totalWins ?? 0).toLocaleString()}
                        </TableCell>
                        <TableCell className="text-right font-mono">
                          {formatCredits(game.totalWagered)}
                        </TableCell>
                        <TableCell className="text-right font-mono">
                          {formatCredits(game.totalPayout)}
                        </TableCell>
                        <TableCell className={`text-right font-mono font-semibold ${gameNetClass}`}>
                          {formatSignedCredits(game.netProfit)}
                        </TableCell>
                        <TableCell className="text-right font-mono">
                          {formatCredits(game.biggestPayout)}
                        </TableCell>
                        <TableCell className="text-right text-xs text-white/65">
                          {formatDateTime(game.lastPlayedAt)}
                        </TableCell>
                      </TableRow>
                    );
                  })}
                </TableBody>
              </Table>
            </CardContent>
          </Card>
        )}
      </section>

      {/* Leaderboard & Audit Trail Tabs */}
      <Tabs value={activeTab} onValueChange={setActiveTab} className="space-y-4">
        <TabsList className="border border-gold/25 bg-felt-dark/80 p-1">
          <TabsTrigger
            value="leaderboard"
            className="text-white/70 data-[state=active]:bg-gold/20 data-[state=active]:text-gold-light"
          >
            <Trophy className="mr-1.5 h-4 w-4" />
            Leaderboard
          </TabsTrigger>
          <TabsTrigger
            value="audit"
            className="text-white/70 data-[state=active]:bg-gold/20 data-[state=active]:text-gold-light"
          >
            <FileText className="mr-1.5 h-4 w-4" />
            Audit Trail
          </TabsTrigger>
        </TabsList>

        {/* Leaderboard Tab */}
        <TabsContent value="leaderboard">
          <Card className="border-gold/30 bg-felt/85 text-white shadow-2xl backdrop-blur-sm">
            <CardHeader className="flex flex-wrap items-center justify-between gap-4">
              <div>
                <CardTitle className="font-heading text-xl text-gold">
                  Top {LEADERBOARD_LIMIT} Players
                </CardTitle>
                <CardDescription className="text-white/70">
                  Ranked by{' '}
                  {leaderboardMetric === 'NET_PROFIT' ? 'Net Profit' : 'Total Wagered'}.
                </CardDescription>
              </div>
              <div className="flex items-center gap-2">
                <Button
                  size="sm"
                  variant={leaderboardMetric === 'NET_PROFIT' ? 'default' : 'outline'}
                  onClick={() => setLeaderboardMetric('NET_PROFIT')}
                  className={
                    leaderboardMetric === 'NET_PROFIT'
                      ? 'bg-gold text-felt-dark hover:bg-gold-light'
                      : 'border-gold/35 bg-transparent text-white/80 hover:bg-gold/10'
                  }
                >
                  Net Profit
                </Button>
                <Button
                  size="sm"
                  variant={leaderboardMetric === 'WAGERED' ? 'default' : 'outline'}
                  onClick={() => setLeaderboardMetric('WAGERED')}
                  className={
                    leaderboardMetric === 'WAGERED'
                      ? 'bg-gold text-felt-dark hover:bg-gold-light'
                      : 'border-gold/35 bg-transparent text-white/80 hover:bg-gold/10'
                  }
                >
                  Wagered
                </Button>
              </div>
            </CardHeader>
            <CardContent className="space-y-4">
              {leaderboardError && (
                <ErrorBanner
                  message={leaderboardError}
                  onRetry={() => fetchLeaderboard(leaderboardMetric)}
                />
              )}

              {leaderboardLoading ? (
                <div className="space-y-2 py-4">
                  {Array.from({ length: 5 }).map((_, idx) => (
                    <div
                      key={idx}
                      className="h-10 w-full animate-pulse rounded bg-white/10"
                    />
                  ))}
                </div>
              ) : leaderboard.length === 0 ? (
                <div className="rounded-lg border border-white/10 bg-felt-dark/40 px-4 py-10 text-center text-sm text-white/65">
                  No leaderboard entries yet. Place a bet to claim the #1 spot!
                </div>
              ) : (
                <Table>
                  <TableHeader>
                    <TableRow className="border-white/10 hover:bg-transparent">
                      <TableHead className="w-24 text-white/70">Rank</TableHead>
                      <TableHead className="text-white/70">Account ID</TableHead>
                      <TableHead className="text-right text-white/70">
                        {leaderboardMetric === 'NET_PROFIT' ? 'Net Profit' : 'Total Wagered'}
                      </TableHead>
                    </TableRow>
                  </TableHeader>
                  <TableBody>
                    {leaderboard.map((entry) => {
                      const isMe =
                        currentAccountId &&
                        String(entry.accountId).toLowerCase() ===
                          String(currentAccountId).toLowerCase();
                      const scoreNum = Number(entry.score ?? 0);
                      const scoreColor =
                        leaderboardMetric === 'NET_PROFIT'
                          ? scoreNum > 0
                            ? 'text-win'
                            : scoreNum < 0
                              ? 'text-lose'
                              : 'text-white'
                          : 'text-gold-light';

                      return (
                        <TableRow
                          key={`${entry.rank}-${entry.accountId}`}
                          className={
                            isMe
                              ? 'border-gold/30 bg-gold/15 hover:bg-gold/20'
                              : 'border-white/10 hover:bg-white/5'
                          }
                        >
                          <TableCell className="font-mono font-bold text-gold">
                            #{entry.rank}
                          </TableCell>
                          <TableCell className="font-mono text-xs sm:text-sm">
                            <div className="flex items-center gap-2">
                              <span className="truncate">{entry.accountId}</span>
                              {isMe && (
                                <Badge className="bg-gold text-felt-dark hover:bg-gold">
                                  You
                                </Badge>
                              )}
                            </div>
                          </TableCell>
                          <TableCell
                            className={`text-right font-mono font-semibold ${scoreColor}`}
                          >
                            {leaderboardMetric === 'NET_PROFIT'
                              ? formatSignedCredits(entry.score)
                              : formatCredits(entry.score)}
                          </TableCell>
                        </TableRow>
                      );
                    })}
                  </TableBody>
                </Table>
              )}
            </CardContent>
          </Card>
        </TabsContent>

        {/* Audit Trail Tab */}
        <TabsContent value="audit">
          <Card className="border-gold/30 bg-felt/85 text-white shadow-2xl backdrop-blur-sm">
            <CardHeader className="flex flex-wrap items-center justify-between gap-4">
              <div>
                <CardTitle className="font-heading text-xl text-gold">
                  Compliance Audit Trail
                </CardTitle>
                <CardDescription className="text-white/70">
                  Immutable event log for your session account.
                  {auditData?.totalElements != null && (
                    <span className="ml-2 font-mono text-xs text-white/60">
                      ({auditData.totalElements.toLocaleString()} total events)
                    </span>
                  )}
                </CardDescription>
              </div>
            </CardHeader>
            <CardContent className="space-y-4">
              {auditError && (
                <ErrorBanner
                  message={auditError}
                  onRetry={() => fetchAudit(auditPage)}
                />
              )}

              {auditLoading ? (
                <div className="space-y-2 py-4">
                  {Array.from({ length: 6 }).map((_, idx) => (
                    <div
                      key={idx}
                      className="h-10 w-full animate-pulse rounded bg-white/10"
                    />
                  ))}
                </div>
              ) : auditEvents.length === 0 ? (
                <div className="rounded-lg border border-white/10 bg-felt-dark/40 px-4 py-10 text-center text-sm text-white/65">
                  No audit events recorded yet for this account.
                </div>
              ) : (
                <>
                  <Table>
                    <TableHeader>
                      <TableRow className="border-white/10 hover:bg-transparent">
                        <TableHead className="text-white/70">Event Type</TableHead>
                        <TableHead className="text-white/70">Game</TableHead>
                        <TableHead className="text-white/70">Occurred At</TableHead>
                        <TableHead className="text-white/70">Aggregate ID</TableHead>
                        <TableHead className="text-white/70">Details</TableHead>
                      </TableRow>
                    </TableHeader>
                    <TableBody>
                      {auditEvents.map((ev) => (
                        <TableRow
                          key={ev.id || ev.eventId}
                          className="border-white/10 hover:bg-white/5"
                        >
                          <TableCell>
                            <Badge
                              variant="outline"
                              className={getEventBadgeClass(ev.eventType)}
                            >
                              {ev.eventType}
                            </Badge>
                          </TableCell>
                          <TableCell>
                            {ev.gameType ? (
                              <Badge
                                variant="outline"
                                className="border-white/20 bg-white/5 text-white/85"
                              >
                                {ev.gameType}
                              </Badge>
                            ) : (
                              <span className="text-white/40">—</span>
                            )}
                          </TableCell>
                          <TableCell className="whitespace-nowrap text-xs text-white/80">
                            {formatDateTime(ev.occurredAt)}
                          </TableCell>
                          <TableCell
                            className="font-mono text-xs text-white/65"
                            title={ev.aggregateId || ''}
                          >
                            {shortUuid(ev.aggregateId)}
                          </TableCell>
                          <TableCell
                            className="max-w-md truncate font-mono text-xs text-white/75"
                            title={ev.payloadJson || ''}
                          >
                            {summarizePayload(ev.payloadJson)}
                          </TableCell>
                        </TableRow>
                      ))}
                    </TableBody>
                  </Table>

                  {/* Pagination */}
                  <div className="flex items-center justify-between border-t border-white/10 pt-4">
                    <span className="text-xs text-white/65">
                      Page{' '}
                      <span className="font-mono text-white">
                        {totalAuditPages > 0 ? auditPage + 1 : 0}
                      </span>{' '}
                      of{' '}
                      <span className="font-mono text-white">
                        {totalAuditPages}
                      </span>
                    </span>
                    <div className="flex items-center gap-2">
                      <Button
                        size="sm"
                        variant="outline"
                        disabled={isFirstAuditPage || auditLoading}
                        onClick={() => setAuditPage((p) => Math.max(0, p - 1))}
                        className="border-gold/35 bg-felt-dark/60 text-white hover:bg-gold/15 disabled:opacity-40"
                      >
                        <ChevronLeft className="mr-1 h-4 w-4" />
                        Previous
                      </Button>
                      <Button
                        size="sm"
                        variant="outline"
                        disabled={isLastAuditPage || auditLoading}
                        onClick={() => setAuditPage((p) => p + 1)}
                        className="border-gold/35 bg-felt-dark/60 text-white hover:bg-gold/15 disabled:opacity-40"
                      >
                        Next
                        <ChevronRight className="ml-1 h-4 w-4" />
                      </Button>
                    </div>
                  </div>
                </>
              )}
            </CardContent>
          </Card>
        </TabsContent>
      </Tabs>
    </div>
  );
}

import { NavLink } from 'react-router';
import { Volume2, VolumeX, Wallet, User } from 'lucide-react';
import { useCasinoStore } from '@/store/useCasinoStore';
import { Button } from '@/components/ui/button';
import { Badge } from '@/components/ui/badge';

const NAV_LINKS = [
  { to: '/dice', label: 'Dice' },
  { to: '/blackjack', label: 'Blackjack' },
  { to: '/fairness', label: 'Fairness' },
  { to: '/stats', label: 'Stats' },
];

function formatBalance(balance) {
  if (balance === null || balance === undefined || Number.isNaN(balance)) {
    return '—';
  }
  return Number(balance).toLocaleString('en-US', {
    minimumFractionDigits: 2,
    maximumFractionDigits: 4,
  });
}

export default function Header() {
  const accountId = useCasinoStore((s) => s.accountId);
  const balance = useCasinoStore((s) => s.balance);
  const isBootstrapping = useCasinoStore((s) => s.isBootstrapping);
  const isMuted = useCasinoStore((s) => s.isMuted);
  const toggleSound = useCasinoStore((s) => s.toggleSound);
  const setWalletModalOpen = useCasinoStore((s) => s.setWalletModalOpen);

  const shortAccount = accountId ? accountId.slice(0, 8) : 'Guest';

  return (
    <header className="sticky top-0 z-40 bg-felt-dark/80 backdrop-blur-md border-b border-gold/20">
      <div className="mx-auto flex h-16 max-w-6xl items-center justify-between gap-4 px-4 sm:px-6">
        <div className="flex items-center gap-6">
          <NavLink
            to="/dice"
            className="font-heading text-xl font-bold tracking-wide text-gold sm:text-2xl"
          >
            CasinoCore
          </NavLink>

          <nav className="hidden items-center gap-1 md:flex" aria-label="Primary">
            {NAV_LINKS.map((item) => (
              <NavLink
                key={item.to}
                to={item.to}
                className={({ isActive }) =>
                  [
                    'rounded-md px-3 py-1.5 text-sm font-medium transition-colors',
                    isActive
                      ? 'bg-gold/15 text-gold border border-gold/40'
                      : 'text-white/75 hover:bg-white/5 hover:text-white border border-transparent',
                  ].join(' ')
                }
              >
                {item.label}
              </NavLink>
            ))}
          </nav>
        </div>

        <div className="flex items-center gap-2 sm:gap-3">
          <div className="flex items-center gap-2 rounded-lg border border-gold/30 bg-black/30 px-3 py-1.5">
            <Wallet className="size-4 text-gold" />
            <span className="font-mono text-sm font-medium text-gold-light">
              {isBootstrapping ? 'Loading...' : `${formatBalance(balance)} CR`}
            </span>
          </div>

          <Button
            size="sm"
            onClick={() => setWalletModalOpen(true)}
            className="bg-gold text-felt-dark font-semibold hover:bg-gold-light"
          >
            + Wallet
          </Button>

          <Button
            type="button"
            variant="ghost"
            size="icon-sm"
            onClick={toggleSound}
            aria-label={isMuted ? 'Unmute sound effects' : 'Mute sound effects'}
            title={isMuted ? 'Unmute sound' : 'Mute sound'}
            className="text-white/80 hover:bg-white/10 hover:text-gold"
          >
            {isMuted ? (
              <VolumeX className="size-4" />
            ) : (
              <Volume2 className="size-4 text-gold" />
            )}
          </Button>

          <Badge
            variant="outline"
            className="hidden sm:inline-flex items-center gap-1.5 border-gold/30 bg-black/25 px-2.5 py-1 font-mono text-xs text-white/80"
            title={accountId || 'Session account'}
          >
            <User className="size-3 text-gold" />
            {shortAccount}
          </Badge>
        </div>
      </div>

      {/* Mobile navigation bar */}
      <nav
        className="flex items-center justify-around border-t border-gold/15 px-2 py-1.5 md:hidden"
        aria-label="Mobile"
      >
        {NAV_LINKS.map((item) => (
          <NavLink
            key={item.to}
            to={item.to}
            className={({ isActive }) =>
              [
                'rounded-md px-2.5 py-1 text-xs font-medium transition-colors',
                isActive
                  ? 'bg-gold/15 text-gold border border-gold/40'
                  : 'text-white/75 hover:text-white border border-transparent',
              ].join(' ')
            }
          >
            {item.label}
          </NavLink>
        ))}
      </nav>
    </header>
  );
}

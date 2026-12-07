import { create } from 'zustand';
import {
  createSession,
  extractApiError,
  getBalance,
  getMyStats,
} from '@/lib/api';
import { getMuted, toggleMuted } from '@/lib/sound';

export const useCasinoStore = create((set, get) => ({
  accountId: null,
  balance: null,
  isBootstrapping: true,
  bootstrapError: null,
  isMuted: getMuted(),
  walletModalOpen: false,

  bootstrapSession: async () => {
    set({ isBootstrapping: true, bootstrapError: null });
    try {
      let balanceData;
      let accountId = get().accountId;

      try {
        balanceData = await getBalance();
      } catch (err) {
        if (err?.response?.status === 401) {
          const session = await createSession();
          if (session?.account_id) {
            accountId = session.account_id;
          }
          balanceData = await getBalance();
        } else {
          throw err;
        }
      }

      set({
        balance: Number(balanceData),
        accountId,
        isBootstrapping: false,
        bootstrapError: null,
      });

      if (!accountId) {
        try {
          const stats = await getMyStats();
          if (stats?.accountId) {
            set({ accountId: stats.accountId });
          }
        } catch {
          // Stats may not be materialized yet for a brand-new account.
        }
      }
    } catch (err) {
      set({
        isBootstrapping: false,
        bootstrapError: extractApiError(err),
      });
    }
  },

  refreshBalance: async () => {
    const balanceData = await getBalance();
    set({ balance: Number(balanceData) });
    return Number(balanceData);
  },

  setBalance: (val) => {
    set({ balance: Number(val) });
  },

  toggleSound: () => {
    const nextMuted = toggleMuted();
    set({ isMuted: nextMuted });
    return nextMuted;
  },

  setWalletModalOpen: (open) => {
    set({ walletModalOpen: Boolean(open) });
  },
}));

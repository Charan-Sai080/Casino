import { useEffect } from 'react';
import { BrowserRouter, Navigate, Route, Routes } from 'react-router';
import { Toaster } from 'sonner';
import Layout from '@/components/Layout';
import DicePage from '@/pages/DicePage';
import BlackjackPage from '@/pages/BlackjackPage';
import FairnessPage from '@/pages/FairnessPage';
import StatsPage from '@/pages/StatsPage';
import { useCasinoStore } from '@/store/useCasinoStore';
import { Button } from '@/components/ui/button';
import { startBackgroundMusic } from '@/lib/sound';

export default function App() {
  const bootstrapSession = useCasinoStore((s) => s.bootstrapSession);
  const isBootstrapping = useCasinoStore((s) => s.isBootstrapping);
  const bootstrapError = useCasinoStore((s) => s.bootstrapError);

  useEffect(() => {
    bootstrapSession();
  }, [bootstrapSession]);

  // Start ambient background music on load (and unlock on first user interaction if browser blocks autoplay)
  useEffect(() => {
    startBackgroundMusic();
    const unlock = () => {
      startBackgroundMusic();
    };
    const events = ['pointerdown', 'keydown', 'touchstart', 'click', 'scroll'];
    events.forEach((evt) => window.addEventListener(evt, unlock, { once: true, passive: true }));
    return () => {
      events.forEach((evt) => window.removeEventListener(evt, unlock));
    };
  }, []);

  return (
    <BrowserRouter>
      <Toaster richColors position="top-right" />
      <Layout>
        {bootstrapError && (
          <div className="mb-4 flex items-center justify-between gap-4 rounded-lg border border-red-500/40 bg-red-950/70 px-4 py-3 text-sm text-red-100">
            <span>Session bootstrap failed: {bootstrapError}</span>
            <Button
              size="sm"
              variant="outline"
              onClick={bootstrapSession}
              className="border-red-400/50 bg-transparent text-red-100 hover:bg-red-900/50"
            >
              Retry
            </Button>
          </div>
        )}
        {isBootstrapping ? (
          <div className="flex min-h-[50vh] items-center justify-center">
            <div className="rounded-xl border border-gold/25 bg-felt-dark/70 px-6 py-4 text-sm text-gold-light">
              Initializing CasinoCore session...
            </div>
          </div>
        ) : (
          <Routes>
            <Route path="/" element={<Navigate to="/dice" replace />} />
            <Route path="/dice" element={<DicePage />} />
            <Route path="/blackjack" element={<BlackjackPage />} />
            <Route path="/fairness" element={<FairnessPage />} />
            <Route path="/stats" element={<StatsPage />} />
            <Route path="*" element={<Navigate to="/dice" replace />} />
          </Routes>
        )}
      </Layout>
    </BrowserRouter>
  );
}

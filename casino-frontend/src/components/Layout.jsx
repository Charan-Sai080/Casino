import Header from '@/components/Header';
import WalletDialog from '@/components/WalletDialog';

export default function Layout({ children }) {
  return (
    <div className="min-h-screen casino-bg relative flex flex-col font-body text-white">
      <div className="fixed inset-0 casino-vignette pointer-events-none" />
      <Header />
      <main className="relative z-10 mx-auto w-full max-w-6xl flex-1 px-4 py-6 sm:px-6">
        {children}
      </main>
      <WalletDialog />
    </div>
  );
}

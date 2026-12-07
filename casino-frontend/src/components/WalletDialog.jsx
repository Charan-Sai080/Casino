import { useState } from 'react';
import { useForm } from 'react-hook-form';
import { zodResolver } from '@hookform/resolvers/zod';
import { z } from 'zod';
import { toast } from 'sonner';
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from '@/components/ui/dialog';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { Input } from '@/components/ui/input';
import { Button } from '@/components/ui/button';
import { useCasinoStore } from '@/store/useCasinoStore';
import {
  createIdempotencyKey,
  extractApiError,
  postWalletTransaction,
} from '@/lib/api';
import { playSound } from '@/lib/sound';

const QUICK_CHIPS = [100, 500, 1000, 5000];

const walletSchema = z.object({
  amount: z
    .string()
    .trim()
    .min(1, 'Amount is required')
    .refine((val) => /^\d+(\.\d{1,4})?$/.test(val), {
      message: 'Enter a positive number with up to 4 decimal places',
    })
    .refine((val) => Number(val) > 0, {
      message: 'Amount must be greater than 0',
    }),
});

export default function WalletDialog() {
  const walletModalOpen = useCasinoStore((s) => s.walletModalOpen);
  const setWalletModalOpen = useCasinoStore((s) => s.setWalletModalOpen);
  const balance = useCasinoStore((s) => s.balance);
  const setBalance = useCasinoStore((s) => s.setBalance);

  const [activeTab, setActiveTab] = useState('DEPOSIT');

  const {
    register,
    handleSubmit,
    setValue,
    reset,
    formState: { errors, isSubmitting },
  } = useForm({
    resolver: zodResolver(walletSchema),
    defaultValues: {
      amount: '100',
    },
  });

  const handleChipClick = (chipAmount) => {
    playSound('chip-put');
    setValue('amount', String(chipAmount), {
      shouldValidate: true,
      shouldDirty: true,
    });
  };

  const onSubmit = async (values) => {
    const amount = Number(values.amount);
    const idempotencyKey = createIdempotencyKey();

    try {
      const newBalance = await postWalletTransaction(
        {
          type: activeTab,
          amount,
        },
        idempotencyKey
      );
      setBalance(newBalance);
      playSound('chip-put');
      toast.success(
        `${activeTab === 'DEPOSIT' ? 'Deposited' : 'Withdrew'} ${amount.toLocaleString('en-US', {
          maximumFractionDigits: 4,
        })} CR`
      );
      reset({ amount: '100' });
      setWalletModalOpen(false);
    } catch (err) {
      toast.error(extractApiError(err));
    }
  };

  return (
    <Dialog open={walletModalOpen} onOpenChange={setWalletModalOpen}>
      <DialogContent className="border-gold/30 bg-felt-dark text-white sm:max-w-md">
        <DialogHeader>
          <DialogTitle className="font-heading text-2xl text-gold">
            Casino Cashier
          </DialogTitle>
          <DialogDescription className="text-white/70">
            Current balance:{' '}
            <span className="font-mono font-semibold text-gold-light">
              {balance !== null && balance !== undefined
                ? Number(balance).toLocaleString('en-US', {
                    minimumFractionDigits: 2,
                    maximumFractionDigits: 4,
                  })
                : '0.00'}{' '}
              CR
            </span>
          </DialogDescription>
        </DialogHeader>

        <Tabs
          value={activeTab}
          onValueChange={setActiveTab}
          className="w-full"
        >
          <TabsList className="grid w-full grid-cols-2 bg-black/40 border border-gold/20">
            <TabsTrigger
              value="DEPOSIT"
              className="text-white/70 data-[state=active]:bg-gold data-[state=active]:text-felt-dark font-semibold"
            >
              DEPOSIT
            </TabsTrigger>
            <TabsTrigger
              value="WITHDRAWAL"
              className="text-white/70 data-[state=active]:bg-gold data-[state=active]:text-felt-dark font-semibold"
            >
              WITHDRAWAL
            </TabsTrigger>
          </TabsList>

          {['DEPOSIT', 'WITHDRAWAL'].map((tabType) => (
            <TabsContent key={tabType} value={tabType} className="mt-4">
              <form onSubmit={handleSubmit(onSubmit)} className="space-y-4">
                <div className="space-y-2">
                  <label
                    htmlFor={`wallet-amount-${tabType}`}
                    className="block text-xs font-medium uppercase tracking-wider text-white/75"
                  >
                    {tabType === 'DEPOSIT' ? 'Deposit Amount' : 'Withdrawal Amount'}
                  </label>
                  <Input
                    id={`wallet-amount-${tabType}`}
                    type="text"
                    inputMode="decimal"
                    placeholder="0.0000"
                    className="border-gold/30 bg-black/30 font-mono text-white placeholder:text-white/40 focus-visible:ring-gold/50"
                    {...register('amount')}
                  />
                  {errors.amount && (
                    <p className="text-xs text-red-400">{errors.amount.message}</p>
                  )}
                </div>

                <div className="space-y-2">
                  <span className="block text-xs font-medium uppercase tracking-wider text-white/60">
                    Quick Chips
                  </span>
                  <div className="grid grid-cols-4 gap-2">
                    {QUICK_CHIPS.map((chip) => (
                      <button
                        key={chip}
                        type="button"
                        onClick={() => handleChipClick(chip)}
                        className="flex flex-col items-center gap-1 rounded-lg border border-gold/25 bg-black/25 p-2 text-xs font-mono text-white/90 transition hover:border-gold hover:bg-gold/10"
                      >
                        <img
                          src={`/chips/chip-${chip}.png`}
                          alt={`${chip} chip`}
                          className="size-7 object-contain"
                        />
                        <span>{chip}</span>
                      </button>
                    ))}
                  </div>
                </div>

                <Button
                  type="submit"
                  disabled={isSubmitting}
                  className="w-full bg-gold text-felt-dark font-semibold hover:bg-gold-light"
                >
                  {isSubmitting
                    ? 'Processing...'
                    : tabType === 'DEPOSIT'
                      ? 'Confirm Deposit'
                      : 'Confirm Withdrawal'}
                </Button>
              </form>
            </TabsContent>
          ))}
        </Tabs>
      </DialogContent>
    </Dialog>
  );
}

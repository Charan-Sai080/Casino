package com.casino.core.game;

import com.casino.core.domain.Account;
import com.casino.core.domain.WalletTransaction;
import com.casino.core.exception.InsufficientFundsException;
import com.casino.core.repository.AccountRepository;
import com.casino.core.repository.WalletTransactionRepository;
import com.casino.core.service.WalletService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GameSettlementServiceTest {

    private RecordingWalletService walletService;
    private GameSettlementService settlementService;

    @BeforeEach
    void setUp() {
        walletService = new RecordingWalletService();
        settlementService = new GameSettlementService(walletService);
    }

    @Test
    void debitBetForwardsBetTransactionWithMetadata() {
        UUID accountId = UUID.randomUUID();
        UUID roundId = UUID.randomUUID();
        BigDecimal betAmount = new BigDecimal("25.5000");
        walletService.nextBalance = new BigDecimal("9974.5000");

        BigDecimal result = settlementService.debitBet(accountId, betAmount, GameType.DICE, roundId, "dice-key-1");

        assertEquals(new BigDecimal("9974.5000"), result);
        assertEquals(1, walletService.calls);
        assertEquals(accountId, walletService.lastAccountId);
        assertEquals(betAmount, walletService.lastAmount);
        assertEquals("BET", walletService.lastType);
        assertEquals("dice-key-1", walletService.lastIdempotencyKey);
        assertEquals(GameType.DICE, walletService.lastGameType);
        assertEquals(roundId, walletService.lastRoundId);
    }

    @Test
    void debitBetRejectsNullOrNonPositiveAmounts() {
        UUID accountId = UUID.randomUUID();
        UUID roundId = UUID.randomUUID();

        assertThrows(IllegalArgumentException.class,
                () -> settlementService.debitBet(accountId, null, GameType.DICE, roundId, "k1"));
        assertThrows(IllegalArgumentException.class,
                () -> settlementService.debitBet(accountId, BigDecimal.ZERO, GameType.DICE, roundId, "k2"));
        assertThrows(IllegalArgumentException.class,
                () -> settlementService.debitBet(accountId, new BigDecimal("-10.00"), GameType.DICE, roundId, "k3"));
        assertEquals(0, walletService.calls);
    }

    @Test
    void creditWinForwardsWinTransactionWithSuffixedIdempotencyKey() {
        UUID accountId = UUID.randomUUID();
        UUID roundId = UUID.randomUUID();
        BigDecimal payout = new BigDecimal("99.0000");
        walletService.nextBalance = new BigDecimal("10073.5000");

        BigDecimal result = settlementService.creditWin(accountId, payout, GameType.DICE, roundId, "dice-key-1");

        assertEquals(new BigDecimal("10073.5000"), result);
        assertEquals(1, walletService.calls);
        assertEquals(accountId, walletService.lastAccountId);
        assertEquals(payout, walletService.lastAmount);
        assertEquals("WIN", walletService.lastType);
        assertEquals("dice-key-1:win", walletService.lastIdempotencyKey);
        assertEquals(GameType.DICE, walletService.lastGameType);
        assertEquals(roundId, walletService.lastRoundId);
    }

    @Test
    void debitBetRejectsNullAccountId() {
        UUID roundId = UUID.randomUUID();

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> settlementService.debitBet(null, new BigDecimal("10.00"), GameType.DICE, roundId, "k1"));
        assertEquals("Account ID cannot be null", ex.getMessage());
        assertEquals(0, walletService.calls);
    }

    @Test
    void debitBetNormalizesBlankAndPaddedIdempotencyKeys() {
        UUID accountId = UUID.randomUUID();
        UUID roundId = UUID.randomUUID();

        settlementService.debitBet(accountId, new BigDecimal("10.00"), GameType.DICE, roundId, "");
        assertNull(walletService.lastIdempotencyKey);

        settlementService.debitBet(accountId, new BigDecimal("10.00"), GameType.DICE, roundId, "   ");
        assertNull(walletService.lastIdempotencyKey);

        settlementService.debitBet(accountId, new BigDecimal("10.00"), GameType.DICE, roundId, "  dice-key-1  ");
        assertEquals("dice-key-1", walletService.lastIdempotencyKey);
    }

    @Test
    void creditWinHandlesNullAndBlankBaseIdempotencyKey() {
        UUID accountId = UUID.randomUUID();
        UUID roundId = UUID.randomUUID();

        settlementService.creditWin(accountId, new BigDecimal("10.00"), GameType.ROULETTE, roundId, null);
        assertEquals(1, walletService.calls);
        assertEquals("WIN", walletService.lastType);
        assertNull(walletService.lastIdempotencyKey);
        assertEquals(GameType.ROULETTE, walletService.lastGameType);

        settlementService.creditWin(accountId, new BigDecimal("10.00"), GameType.ROULETTE, roundId, "");
        assertNull(walletService.lastIdempotencyKey);

        settlementService.creditWin(accountId, new BigDecimal("10.00"), GameType.ROULETTE, roundId, "   ");
        assertNull(walletService.lastIdempotencyKey);

        settlementService.creditWin(accountId, new BigDecimal("10.00"), GameType.ROULETTE, roundId, "  base-key  ");
        assertEquals("base-key:win", walletService.lastIdempotencyKey);
    }

    @Test
    void creditWinRejectsNullAccountId() {
        UUID roundId = UUID.randomUUID();

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> settlementService.creditWin(null, new BigDecimal("10.00"), GameType.DICE, roundId, "k1"));
        assertEquals("Account ID cannot be null", ex.getMessage());
        assertEquals(0, walletService.calls);
    }

    @Test
    void creditWinRejectsNullOrNonPositivePayouts() {
        UUID accountId = UUID.randomUUID();
        UUID roundId = UUID.randomUUID();

        assertThrows(IllegalArgumentException.class,
                () -> settlementService.creditWin(accountId, null, GameType.DICE, roundId, "k1"));
        assertThrows(IllegalArgumentException.class,
                () -> settlementService.creditWin(accountId, BigDecimal.ZERO, GameType.DICE, roundId, "k2"));
        assertThrows(IllegalArgumentException.class,
                () -> settlementService.creditWin(accountId, new BigDecimal("-0.01"), GameType.DICE, roundId, "k3"));
        assertEquals(0, walletService.calls);
    }

    @Test
    void refundPushForwardsRefundTransactionWithSuffixedIdempotencyKey() {
        UUID accountId = UUID.randomUUID();
        UUID roundId = UUID.randomUUID();
        BigDecimal refundAmount = new BigDecimal("50.0000");
        walletService.nextBalance = new BigDecimal("1000.0000");

        BigDecimal result = settlementService.refundPush(accountId, refundAmount, GameType.BLACKJACK, roundId, "bj-key-1");

        assertEquals(new BigDecimal("1000.0000"), result);
        assertEquals(1, walletService.calls);
        assertEquals(accountId, walletService.lastAccountId);
        assertEquals(refundAmount, walletService.lastAmount);
        assertEquals("REFUND", walletService.lastType);
        assertEquals("bj-key-1:refund", walletService.lastIdempotencyKey);
        assertEquals(GameType.BLACKJACK, walletService.lastGameType);
        assertEquals(roundId, walletService.lastRoundId);
    }

    @Test
    void refundPushHandlesNullAndBlankBaseIdempotencyKey() {
        UUID accountId = UUID.randomUUID();
        UUID roundId = UUID.randomUUID();

        settlementService.refundPush(accountId, new BigDecimal("10.00"), GameType.BLACKJACK, roundId, null);
        assertEquals("REFUND", walletService.lastType);
        assertNull(walletService.lastIdempotencyKey);

        settlementService.refundPush(accountId, new BigDecimal("10.00"), GameType.BLACKJACK, roundId, "");
        assertNull(walletService.lastIdempotencyKey);

        settlementService.refundPush(accountId, new BigDecimal("10.00"), GameType.BLACKJACK, roundId, "   ");
        assertNull(walletService.lastIdempotencyKey);

        settlementService.refundPush(accountId, new BigDecimal("10.00"), GameType.BLACKJACK, roundId, "  bj-key-2  ");
        assertEquals("bj-key-2:refund", walletService.lastIdempotencyKey);
    }

    @Test
    void refundPushRejectsInvalidInputs() {
        UUID accountId = UUID.randomUUID();
        UUID roundId = UUID.randomUUID();

        IllegalArgumentException accountEx = assertThrows(IllegalArgumentException.class,
                () -> settlementService.refundPush(null, new BigDecimal("10.00"), GameType.BLACKJACK, roundId, "k1"));
        assertEquals("Account ID cannot be null", accountEx.getMessage());

        assertThrows(IllegalArgumentException.class,
                () -> settlementService.refundPush(accountId, null, GameType.BLACKJACK, roundId, "k1"));
        assertThrows(IllegalArgumentException.class,
                () -> settlementService.refundPush(accountId, BigDecimal.ZERO, GameType.BLACKJACK, roundId, "k2"));
        assertThrows(IllegalArgumentException.class,
                () -> settlementService.refundPush(accountId, new BigDecimal("-5.00"), GameType.BLACKJACK, roundId, "k3"));
        assertThrows(IllegalArgumentException.class,
                () -> settlementService.refundPush(accountId, new BigDecimal("10.00"), null, roundId, "k4"));
        assertEquals(0, walletService.calls);
    }

    @Test
    void realWalletServiceRecordsGameTypeRoundIdAndChecksInsufficientFunds() throws Exception {
        UUID accountId = UUID.randomUUID();
        UUID roundId = UUID.randomUUID();
        Account account = new Account();
        Field idField = Account.class.getDeclaredField("id");
        idField.setAccessible(true);
        idField.set(account, accountId);

        List<WalletTransaction> ledger = new ArrayList<>();
        WalletTransaction grant = new WalletTransaction();
        grant.setAccount(account);
        grant.setAmount(new BigDecimal("100.0000"));
        grant.setTransactionType("INITIAL_GRANT");
        grant.setIdempotencyKey("grant-1");
        ledger.add(grant);

        AccountRepository accountRepository = (AccountRepository) Proxy.newProxyInstance(
                AccountRepository.class.getClassLoader(),
                new Class<?>[]{AccountRepository.class},
                (proxy, method, args) -> {
                    if ("findByIdForUpdate".equals(method.getName()) && accountId.equals(args[0])) {
                        return Optional.of(account);
                    }
                    throw new UnsupportedOperationException("Unexpected AccountRepository call: " + method.getName());
                }
        );

        WalletTransactionRepository txRepository = (WalletTransactionRepository) Proxy.newProxyInstance(
                WalletTransactionRepository.class.getClassLoader(),
                new Class<?>[]{WalletTransactionRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getBalanceForAccount" -> ledger.stream()
                            .map(WalletTransaction::getAmount)
                            .reduce(BigDecimal.ZERO, BigDecimal::add);
                    case "save" -> {
                        WalletTransaction tx = (WalletTransaction) args[0];
                        ledger.add(tx);
                        yield tx;
                    }
                    default -> throw new UnsupportedOperationException("Unexpected WalletTransactionRepository call: " + method.getName());
                }
        );

        WalletService realWalletService = new WalletService(accountRepository, txRepository);
        GameSettlementService realSettlement = new GameSettlementService(realWalletService);

        BigDecimal afterBet = realSettlement.debitBet(accountId, new BigDecimal("40.0000"), GameType.DICE, roundId, "round-key");
        assertEquals(new BigDecimal("60.0000"), afterBet);

        BigDecimal afterWin = realSettlement.creditWin(accountId, new BigDecimal("79.2000"), GameType.DICE, roundId, "round-key");
        assertEquals(new BigDecimal("139.2000"), afterWin);

        WalletTransaction betTx = ledger.get(1);
        assertEquals(new BigDecimal("-40.0000"), betTx.getAmount());
        assertEquals("BET", betTx.getTransactionType());
        assertEquals("round-key", betTx.getIdempotencyKey());
        assertEquals(GameType.DICE, betTx.getGameType());
        assertEquals(roundId, betTx.getRoundId());

        WalletTransaction winTx = ledger.get(2);
        assertEquals(new BigDecimal("79.2000"), winTx.getAmount());
        assertEquals("WIN", winTx.getTransactionType());
        assertEquals("round-key:win", winTx.getIdempotencyKey());
        assertEquals(GameType.DICE, winTx.getGameType());
        assertEquals(roundId, winTx.getRoundId());

        UUID pushRoundId = UUID.randomUUID();
        BigDecimal afterSecondBet = realSettlement.debitBet(accountId, new BigDecimal("20.0000"), GameType.BLACKJACK, pushRoundId, "bj-key");
        assertEquals(new BigDecimal("119.2000"), afterSecondBet);

        BigDecimal afterRefund = realSettlement.refundPush(accountId, new BigDecimal("20.0000"), GameType.BLACKJACK, pushRoundId, "bj-key");
        assertEquals(new BigDecimal("139.2000"), afterRefund);

        WalletTransaction refundTx = ledger.get(4);
        assertEquals(new BigDecimal("20.0000"), refundTx.getAmount());
        assertEquals("REFUND", refundTx.getTransactionType());
        assertEquals("bj-key:refund", refundTx.getIdempotencyKey());
        assertEquals(GameType.BLACKJACK, refundTx.getGameType());
        assertEquals(pushRoundId, refundTx.getRoundId());

        assertThrows(InsufficientFundsException.class,
                () -> realSettlement.debitBet(accountId, new BigDecimal("200.0000"), GameType.DICE, UUID.randomUUID(), "too-big"));
    }

    private static class RecordingWalletService extends WalletService {
        private int calls;
        private UUID lastAccountId;
        private BigDecimal lastAmount;
        private String lastType;
        private String lastIdempotencyKey;
        private GameType lastGameType;
        private UUID lastRoundId;
        private BigDecimal nextBalance = BigDecimal.ZERO;

        RecordingWalletService() {
            super(null, null);
        }

        @Override
        public BigDecimal processTransaction(UUID accountId,
                                             BigDecimal amount,
                                             String type,
                                             String idempotencyKey,
                                             GameType gameType,
                                             UUID roundId) {
            this.calls++;
            this.lastAccountId = accountId;
            this.lastAmount = amount;
            this.lastType = type;
            this.lastIdempotencyKey = idempotencyKey;
            this.lastGameType = gameType;
            this.lastRoundId = roundId;
            return nextBalance;
        }
    }
}

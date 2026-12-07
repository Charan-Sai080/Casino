package com.casino.core.game;

import com.casino.core.service.WalletService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Reusable transactional settlement facade coordinating wallet {@code BET} debits and {@code WIN} payouts
 * with deterministic idempotency keys and game/round tagging.
 */
@Service
public class GameSettlementService {

    private static final String TRANSACTION_TYPE_BET = "BET";
    private static final String TRANSACTION_TYPE_WIN = "WIN";
    private static final String TRANSACTION_TYPE_REFUND = "REFUND";

    private final WalletService walletService;

    public GameSettlementService(WalletService walletService) {
        this.walletService = walletService;
    }

    @Transactional
    public BigDecimal debitBet(UUID accountId,
                               BigDecimal betAmount,
                               GameType gameType,
                               UUID roundId,
                               String idempotencyKey) {
        if (accountId == null) {
            throw new IllegalArgumentException("Account ID cannot be null");
        }
        if (betAmount == null || betAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("betAmount must be greater than 0");
        }
        String normalizedKey = normalizeIdempotencyKey(idempotencyKey);
        return walletService.processTransaction(
                accountId,
                betAmount,
                TRANSACTION_TYPE_BET,
                normalizedKey,
                gameType,
                roundId
        );
    }

    @Transactional
    public BigDecimal creditWin(UUID accountId,
                                BigDecimal payout,
                                GameType gameType,
                                UUID roundId,
                                String baseIdempotencyKey) {
        if (accountId == null) {
            throw new IllegalArgumentException("Account ID cannot be null");
        }
        if (payout == null || payout.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("payout must be greater than 0");
        }
        String normalizedBaseKey = normalizeIdempotencyKey(baseIdempotencyKey);
        String winIdempotencyKey = normalizedBaseKey != null ? normalizedBaseKey + ":win" : null;
        return walletService.processTransaction(
                accountId,
                payout,
                TRANSACTION_TYPE_WIN,
                winIdempotencyKey,
                gameType,
                roundId
        );
    }

    @Transactional
    public BigDecimal refundPush(UUID accountId,
                                 BigDecimal amount,
                                 GameType gameType,
                                 UUID roundId,
                                 String baseIdempotencyKey) {
        if (accountId == null) {
            throw new IllegalArgumentException("Account ID cannot be null");
        }
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("amount must be greater than 0");
        }
        if (gameType == null) {
            throw new IllegalArgumentException("gameType must not be null");
        }
        String normalizedBaseKey = normalizeIdempotencyKey(baseIdempotencyKey);
        String refundKey = normalizedBaseKey != null ? normalizedBaseKey + ":refund" : null;
        return walletService.processTransaction(
                accountId,
                amount,
                TRANSACTION_TYPE_REFUND,
                refundKey,
                gameType,
                roundId
        );
    }

    private static String normalizeIdempotencyKey(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        return key.trim();
    }
}

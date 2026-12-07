package com.casino.core.game.dice;

import com.casino.core.event.DomainEventPublisher;
import com.casino.core.event.GameResolvedPayload;
import com.casino.core.fairness.GameSeedRepository;
import com.casino.core.fairness.ProvablyFairService;
import com.casino.core.fairness.SeedConsumption;
import com.casino.core.fairness.SeedService;
import com.casino.core.game.GameEngine;
import com.casino.core.game.GameSettlementService;
import com.casino.core.game.GameType;
import com.casino.core.game.dice.dto.DiceBetHistoryItem;
import com.casino.core.game.dice.dto.DiceBetRequest;
import com.casino.core.game.dice.dto.DiceBetResponse;
import com.casino.core.observability.CasinoMetricsRegistry;
import com.casino.core.repository.AccountRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;

/**
 * Provably fair Dice game engine enforcing strict lock ordering (Account then GameSeed),
 * 1.00% house edge payout math, and immutable round audit persistence.
 */
@Service
public class DiceGameEngine implements GameEngine<DiceBetRequest, DiceBetResponse> {

    private static final BigDecimal MIN_TARGET = new BigDecimal("1.00");
    private static final BigDecimal MAX_TARGET = new BigDecimal("98.00");
    private static final BigDecimal MAX_ROLL_SPACE = new BigDecimal("99.99");
    private static final BigDecimal RTP_PERCENT = new BigDecimal("99.00");
    private static final BigDecimal ZERO_PAYOUT = BigDecimal.ZERO.setScale(4, RoundingMode.HALF_EVEN);

    private static final int AMOUNT_SCALE = 4;
    private static final int TARGET_SCALE = 2;
    private static final int MULTIPLIER_SCALE = 4;
    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 128;

    private final GameSettlementService gameSettlementService;
    private final SeedService seedService;
    private final ProvablyFairService provablyFairService;
    private final DiceBetRepository diceBetRepository;
    private final AccountRepository accountRepository;
    private final GameSeedRepository gameSeedRepository;
    private final DomainEventPublisher domainEventPublisher;
    private final CasinoMetricsRegistry casinoMetricsRegistry;

    public DiceGameEngine(GameSettlementService gameSettlementService,
                          SeedService seedService,
                          ProvablyFairService provablyFairService,
                          DiceBetRepository diceBetRepository,
                          AccountRepository accountRepository,
                          GameSeedRepository gameSeedRepository,
                          DomainEventPublisher domainEventPublisher,
                          CasinoMetricsRegistry casinoMetricsRegistry) {
        this.gameSettlementService = gameSettlementService;
        this.seedService = seedService;
        this.provablyFairService = provablyFairService;
        this.diceBetRepository = diceBetRepository;
        this.accountRepository = accountRepository;
        this.gameSeedRepository = gameSeedRepository;
        this.domainEventPublisher = domainEventPublisher;
        this.casinoMetricsRegistry = casinoMetricsRegistry;
    }

    @Override
    public GameType getGameType() {
        return GameType.DICE;
    }

    @Override
    @Transactional
    public DiceBetResponse play(UUID accountId, DiceBetRequest request, String idempotencyKey) {
        validateAccountId(accountId);
        if (request == null) {
            throw new IllegalArgumentException("request must not be null");
        }
        if (request.condition() == null) {
            throw new IllegalArgumentException("condition must not be null");
        }

        BigDecimal normalizedBetAmount = normalizeAndValidateBetAmount(request.betAmount());
        BigDecimal normalizedTarget = normalizeAndValidateTarget(request.target());

        BigDecimal winChance = computeWinChance(normalizedTarget, request.condition());
        BigDecimal multiplier = RTP_PERCENT.divide(winChance, MULTIPLIER_SCALE, RoundingMode.HALF_EVEN);

        UUID roundId = UUID.randomUUID();
        String normalizedIdempotencyKey = normalizeIdempotencyKey(idempotencyKey);

        // Strict lock order 1: Account (via GameSettlementService -> WalletService)
        BigDecimal balanceAfterBet = gameSettlementService.debitBet(
                accountId,
                normalizedBetAmount,
                GameType.DICE,
                roundId,
                normalizedIdempotencyKey
        );

        // Strict lock order 2: GameSeed
        SeedConsumption consumed = seedService.consumeNextNonce(accountId);

        BigDecimal rollResult = provablyFairService.deriveDiceRoll(
                consumed.serverSeed(),
                consumed.clientSeed(),
                consumed.nonce()
        );

        boolean won = isWin(rollResult, normalizedTarget, request.condition());
        BigDecimal payout = won
                ? normalizedBetAmount.multiply(multiplier).setScale(AMOUNT_SCALE, RoundingMode.HALF_EVEN)
                : ZERO_PAYOUT;

        BigDecimal finalBalance = won
                ? gameSettlementService.creditWin(
                        accountId,
                        payout,
                        GameType.DICE,
                        roundId,
                        normalizedIdempotencyKey
                )
                : balanceAfterBet;

        DiceBet bet = new DiceBet();
        bet.setId(roundId);
        bet.setAccount(accountRepository.getReferenceById(accountId));
        bet.setSeed(gameSeedRepository.getReferenceById(consumed.seedId()));
        bet.setBetAmount(normalizedBetAmount);
        bet.setTarget(normalizedTarget);
        bet.setCondition(request.condition());
        bet.setWinChance(winChance);
        bet.setMultiplier(multiplier);
        bet.setRollResult(rollResult);
        bet.setPayout(payout);
        bet.setWon(won);
        bet.setServerSeedHash(consumed.serverSeedHash());
        bet.setClientSeed(consumed.clientSeed());
        bet.setNonce(consumed.nonce());
        bet.setIdempotencyKey(normalizedIdempotencyKey);

        DiceBet savedBet = diceBetRepository.saveAndFlush(bet);
        domainEventPublisher.recordGameResolved(new GameResolvedPayload(
                roundId,
                accountId,
                GameType.DICE,
                normalizedBetAmount,
                payout,
                payout.subtract(normalizedBetAmount),
                won,
                won ? "WIN" : "LOSS",
                savedBet.getCreatedAt()
        ));
        casinoMetricsRegistry.recordBet(GameType.DICE, normalizedBetAmount, won ? "WIN" : "LOSS");

        return new DiceBetResponse(
                savedBet.getId(),
                savedBet.getBetAmount(),
                savedBet.getTarget(),
                savedBet.getCondition(),
                savedBet.getWinChance(),
                savedBet.getMultiplier(),
                savedBet.getRollResult(),
                savedBet.isWon(),
                savedBet.getPayout(),
                finalBalance,
                savedBet.getServerSeedHash(),
                savedBet.getClientSeed(),
                savedBet.getNonce(),
                savedBet.getCreatedAt()
        );
    }

    @Transactional(readOnly = true)
    public Page<DiceBetHistoryItem> getHistory(UUID accountId, Pageable pageable) {
        validateAccountId(accountId);
        if (pageable == null) {
            throw new IllegalArgumentException("pageable must not be null");
        }
        return diceBetRepository.findByAccountIdOrderByCreatedAtDesc(accountId, pageable)
                .map(DiceBetHistoryItem::from);
    }

    private static BigDecimal normalizeAndValidateBetAmount(BigDecimal betAmount) {
        if (betAmount == null || betAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("betAmount must be greater than 0");
        }
        try {
            return betAmount.setScale(AMOUNT_SCALE, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("betAmount must have at most 4 decimal places", ex);
        }
    }

    private static BigDecimal normalizeAndValidateTarget(BigDecimal target) {
        if (target == null) {
            throw new IllegalArgumentException("target must not be null");
        }
        BigDecimal normalized;
        try {
            normalized = target.setScale(TARGET_SCALE, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("target must have at most 2 decimal places", ex);
        }
        if (normalized.compareTo(MIN_TARGET) < 0 || normalized.compareTo(MAX_TARGET) > 0) {
            throw new IllegalArgumentException("target must be between 1.00 and 98.00");
        }
        return normalized;
    }

    private static BigDecimal computeWinChance(BigDecimal target, DiceCondition condition) {
        return switch (condition) {
            case UNDER -> target;
            case OVER -> MAX_ROLL_SPACE.subtract(target);
        };
    }

    private static boolean isWin(BigDecimal rollResult, BigDecimal target, DiceCondition condition) {
        return switch (condition) {
            case UNDER -> rollResult.compareTo(target) < 0;
            case OVER -> rollResult.compareTo(target) > 0;
        };
    }

    private static void validateAccountId(UUID accountId) {
        if (accountId == null) {
            throw new IllegalArgumentException("accountId must not be null");
        }
    }

    private static String normalizeIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return null;
        }
        String normalized = idempotencyKey.trim();
        if (normalized.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new IllegalArgumentException("idempotencyKey must be at most 128 characters");
        }
        return normalized;
    }
}

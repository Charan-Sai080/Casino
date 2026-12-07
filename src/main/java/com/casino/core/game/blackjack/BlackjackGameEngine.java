package com.casino.core.game.blackjack;

import com.casino.core.event.DomainEventPublisher;
import com.casino.core.event.GameResolvedPayload;
import com.casino.core.fairness.GameSeedRepository;
import com.casino.core.fairness.SeedConsumption;
import com.casino.core.fairness.SeedService;
import com.casino.core.game.GameSettlementService;
import com.casino.core.game.GameType;
import com.casino.core.game.blackjack.dto.BlackjackActionRequest;
import com.casino.core.game.blackjack.dto.BlackjackRoundView;
import com.casino.core.game.blackjack.dto.StartBlackjackRequest;
import com.casino.core.game.card.Card;
import com.casino.core.game.card.ProvablyFairDeckService;
import com.casino.core.observability.CasinoMetricsRegistry;
import com.casino.core.repository.AccountRepository;
import com.casino.core.repository.WalletTransactionRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Authoritative single-player Blackjack engine enforcing strict global lock ordering
 * ({@code Account -> GameSeed} on start, {@code Account -> BlackjackRound} on actions),
 * standard 3:2 natural Blackjack payouts, S17 dealer rules, and idempotent action replay protection.
 */
@Service
public class BlackjackGameEngine {

    private static final int AMOUNT_SCALE = 4;
    private static final int MAX_BET_INTEGER_DIGITS = 15;
    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 128;
    private static final int BLACKJACK_SCORE = 21;
    private static final int DEALER_STAND_SCORE = 17;
    private static final int INITIAL_DEAL_INDEX = 4;

    private static final BigDecimal ZERO_PAYOUT = BigDecimal.ZERO.setScale(AMOUNT_SCALE, RoundingMode.HALF_EVEN);
    private static final BigDecimal BLACKJACK_PAYOUT_MULTIPLIER = new BigDecimal("2.5000");
    private static final BigDecimal WIN_PAYOUT_MULTIPLIER = new BigDecimal("2.0000");
    private static final BigDecimal DOUBLE_BET_MULTIPLIER = new BigDecimal("2.0000");

    private final GameSettlementService gameSettlementService;
    private final SeedService seedService;
    private final ProvablyFairDeckService provablyFairDeckService;
    private final BlackjackRoundRepository blackjackRoundRepository;
    private final AccountRepository accountRepository;
    private final GameSeedRepository gameSeedRepository;
    private final WalletTransactionRepository walletTransactionRepository;
    private final DomainEventPublisher domainEventPublisher;
    private final CasinoMetricsRegistry casinoMetricsRegistry;

    public BlackjackGameEngine(GameSettlementService gameSettlementService,
                               SeedService seedService,
                               ProvablyFairDeckService provablyFairDeckService,
                               BlackjackRoundRepository blackjackRoundRepository,
                               AccountRepository accountRepository,
                               GameSeedRepository gameSeedRepository,
                               WalletTransactionRepository walletTransactionRepository,
                               DomainEventPublisher domainEventPublisher,
                               CasinoMetricsRegistry casinoMetricsRegistry) {
        this.gameSettlementService = gameSettlementService;
        this.seedService = seedService;
        this.provablyFairDeckService = provablyFairDeckService;
        this.blackjackRoundRepository = blackjackRoundRepository;
        this.accountRepository = accountRepository;
        this.gameSeedRepository = gameSeedRepository;
        this.walletTransactionRepository = walletTransactionRepository;
        this.domainEventPublisher = domainEventPublisher;
        this.casinoMetricsRegistry = casinoMetricsRegistry;
    }

    @Transactional
    public BlackjackRoundView startRound(UUID accountId,
                                         StartBlackjackRequest request,
                                         String idempotencyKey) {
        validateAccountId(accountId);
        if (request == null) {
            throw new IllegalArgumentException("request must not be null");
        }
        BigDecimal normalizedBet = normalizeAndValidateBetAmount(request.betAmount());
        String normalizedKey = normalizeIdempotencyKey(idempotencyKey);

        UUID roundId = UUID.randomUUID();

        // Lock Order 1: Account (via GameSettlementService -> WalletService)
        BigDecimal balanceAfterBet = gameSettlementService.debitBet(
                accountId,
                normalizedBet,
                GameType.BLACKJACK,
                roundId,
                normalizedKey
        );

        if (blackjackRoundRepository.existsByAccountIdAndState(accountId, BlackjackState.PLAYER_TURN)) {
            throw new IllegalStateException("Finish active Blackjack round before starting a new one");
        }

        // Lock Order 2: GameSeed
        SeedConsumption consumed = seedService.consumeNextNonce(accountId);

        List<Card> deck = provablyFairDeckService.shuffleDeck(
                consumed.serverSeed(),
                consumed.clientSeed(),
                consumed.nonce()
        );
        if (deck == null || deck.size() < INITIAL_DEAL_INDEX) {
            throw new IllegalStateException("Shuffled deck must contain at least 4 cards");
        }

        List<Card> playerCards = List.of(deck.get(0), deck.get(2));
        List<Card> dealerCards = List.of(deck.get(1), deck.get(3));

        boolean playerNatural = BlackjackHandEvaluator.isBlackjack(playerCards);
        boolean dealerNatural = BlackjackHandEvaluator.isBlackjack(dealerCards);

        BlackjackState state;
        BlackjackOutcome outcome;
        BigDecimal payout;
        BigDecimal finalBalance;
        Instant completedAt;

        if (playerNatural && dealerNatural) {
            state = BlackjackState.COMPLETED;
            outcome = BlackjackOutcome.PUSH;
            payout = normalizedBet;
            finalBalance = gameSettlementService.refundPush(
                    accountId,
                    payout,
                    GameType.BLACKJACK,
                    roundId,
                    normalizedKey
            );
            completedAt = Instant.now();
        } else if (playerNatural) {
            state = BlackjackState.COMPLETED;
            outcome = BlackjackOutcome.PLAYER_BLACKJACK;
            payout = normalizedBet.multiply(BLACKJACK_PAYOUT_MULTIPLIER)
                    .setScale(AMOUNT_SCALE, RoundingMode.HALF_EVEN);
            finalBalance = gameSettlementService.creditWin(
                    accountId,
                    payout,
                    GameType.BLACKJACK,
                    roundId,
                    normalizedKey
            );
            completedAt = Instant.now();
        } else if (dealerNatural) {
            state = BlackjackState.COMPLETED;
            outcome = BlackjackOutcome.DEALER_WIN;
            payout = ZERO_PAYOUT;
            finalBalance = balanceAfterBet;
            completedAt = Instant.now();
        } else {
            state = BlackjackState.PLAYER_TURN;
            outcome = null;
            payout = ZERO_PAYOUT;
            finalBalance = balanceAfterBet;
            completedAt = null;
        }

        BlackjackRound round = new BlackjackRound();
        round.setId(roundId);
        round.setAccount(accountRepository.getReferenceById(accountId));
        round.setSeed(gameSeedRepository.getReferenceById(consumed.seedId()));
        round.setInitialBet(normalizedBet);
        round.setTotalBet(normalizedBet);
        round.setPayout(payout);
        round.setDoubled(false);
        round.setState(state);
        round.setOutcome(outcome);
        round.setDeckCardList(deck);
        round.setNextDrawIndex(INITIAL_DEAL_INDEX);
        round.setPlayerCardList(playerCards);
        round.setDealerCardList(dealerCards);
        round.setActionHistory("");
        round.setActionCount(0);
        round.setServerSeedHash(consumed.serverSeedHash());
        round.setClientSeed(consumed.clientSeed());
        round.setNonce(consumed.nonce());
        round.setIdempotencyKey(normalizedKey);
        round.setLastActionIdempotencyKey(null);
        round.setCompletedAt(completedAt);

        BlackjackRound saved = blackjackRoundRepository.saveAndFlush(round);
        if (saved.getState() == BlackjackState.COMPLETED) {
            emitGameResolved(accountId, saved);
        }
        return BlackjackRoundView.from(saved, finalBalance);
    }

    @Transactional
    public BlackjackRoundView performAction(UUID accountId,
                                            UUID roundId,
                                            BlackjackActionRequest request,
                                            String actionIdempotencyKey) {
        validateAccountId(accountId);
        validateRoundId(roundId);
        if (request == null) {
            throw new IllegalArgumentException("request must not be null");
        }
        if (request.action() == null) {
            throw new IllegalArgumentException("action must not be null");
        }
        String normalizedActionKey = normalizeIdempotencyKey(actionIdempotencyKey);

        // Lock Order 1: Account
        accountRepository.findByIdForUpdate(accountId)
                .orElseThrow(() -> new IllegalArgumentException("Account not found"));

        // Lock Order 3: BlackjackRound
        BlackjackRound round = blackjackRoundRepository.findByIdAndAccountIdForUpdate(roundId, accountId)
                .orElseThrow(() -> new IllegalArgumentException("Blackjack round not found"));

        if (normalizedActionKey != null && normalizedActionKey.equals(round.getLastActionIdempotencyKey())) {
            return BlackjackRoundView.from(round, walletTransactionRepository.getBalanceForAccount(accountId));
        }

        if (round.getState() != BlackjackState.PLAYER_TURN) {
            throw new IllegalStateException("Round is not in PLAYER_TURN state");
        }

        List<Card> deck = round.getDeckCardList();
        List<Card> playerCards = new ArrayList<>(round.getPlayerCardList());
        List<Card> dealerCards = new ArrayList<>(round.getDealerCardList());
        List<BlackjackAction> actions = new ArrayList<>(round.getActionHistoryList());
        int drawIndex = round.getNextDrawIndex();

        BigDecimal finalBalance;
        switch (request.action()) {
            case HIT -> {
                playerCards.add(drawNextCard(deck, drawIndex++));
                actions.add(BlackjackAction.HIT);
                int playerScore = BlackjackHandEvaluator.calculateScore(playerCards);
                if (playerScore > BLACKJACK_SCORE) {
                    round.setState(BlackjackState.COMPLETED);
                    round.setOutcome(BlackjackOutcome.PLAYER_BUST);
                    round.setPayout(ZERO_PAYOUT);
                    round.setCompletedAt(Instant.now());
                    round.setNextDrawIndex(drawIndex);
                    finalBalance = walletTransactionRepository.getBalanceForAccount(accountId);
                } else if (playerScore == BLACKJACK_SCORE) {
                    finalBalance = resolveDealerTurnAndSettle(
                            accountId,
                            round,
                            deck,
                            playerCards,
                            dealerCards,
                            drawIndex,
                            normalizedActionKey,
                            null
                    );
                } else {
                    round.setNextDrawIndex(drawIndex);
                    finalBalance = walletTransactionRepository.getBalanceForAccount(accountId);
                }
            }
            case STAND -> {
                actions.add(BlackjackAction.STAND);
                finalBalance = resolveDealerTurnAndSettle(
                        accountId,
                        round,
                        deck,
                        playerCards,
                        dealerCards,
                        drawIndex,
                        normalizedActionKey,
                        null
                );
            }
            case DOUBLE_DOWN -> {
                if (playerCards.size() != 2 || round.isDoubled()) {
                    throw new IllegalStateException("DOUBLE_DOWN is only allowed on the initial 2-card hand");
                }
                BigDecimal balanceAfterDoubleDebit = gameSettlementService.debitBet(
                        accountId,
                        round.getInitialBet(),
                        GameType.BLACKJACK,
                        round.getId(),
                        normalizedActionKey
                );
                round.setDoubled(true);
                round.setTotalBet(
                        round.getInitialBet()
                                .multiply(DOUBLE_BET_MULTIPLIER)
                                .setScale(AMOUNT_SCALE, RoundingMode.HALF_EVEN)
                );

                playerCards.add(drawNextCard(deck, drawIndex++));
                actions.add(BlackjackAction.DOUBLE_DOWN);

                if (BlackjackHandEvaluator.calculateScore(playerCards) > BLACKJACK_SCORE) {
                    round.setState(BlackjackState.COMPLETED);
                    round.setOutcome(BlackjackOutcome.PLAYER_BUST);
                    round.setPayout(ZERO_PAYOUT);
                    round.setCompletedAt(Instant.now());
                    round.setNextDrawIndex(drawIndex);
                    finalBalance = balanceAfterDoubleDebit;
                } else {
                    finalBalance = resolveDealerTurnAndSettle(
                            accountId,
                            round,
                            deck,
                            playerCards,
                            dealerCards,
                            drawIndex,
                            normalizedActionKey,
                            balanceAfterDoubleDebit
                    );
                }
            }
            default -> throw new IllegalArgumentException("Unsupported BlackjackAction: " + request.action());
        }

        round.setPlayerCardList(playerCards);
        round.setDealerCardList(dealerCards);
        round.setActionHistoryList(actions);
        round.setActionCount(actions.size());
        round.setLastActionIdempotencyKey(normalizedActionKey);

        BlackjackRound saved = blackjackRoundRepository.saveAndFlush(round);
        if (saved.getState() == BlackjackState.COMPLETED) {
            emitGameResolved(accountId, saved);
        }
        return BlackjackRoundView.from(saved, finalBalance);
    }

    @Transactional(readOnly = true)
    public Optional<BlackjackRoundView> getActiveRound(UUID accountId) {
        validateAccountId(accountId);
        return blackjackRoundRepository.findFirstByAccountIdAndStateOrderByCreatedAtDesc(
                        accountId,
                        BlackjackState.PLAYER_TURN
                )
                .map(round -> BlackjackRoundView.from(
                        round,
                        walletTransactionRepository.getBalanceForAccount(accountId)
                ));
    }

    @Transactional(readOnly = true)
    public BlackjackRoundView getRound(UUID accountId, UUID roundId) {
        validateAccountId(accountId);
        validateRoundId(roundId);
        BlackjackRound round = blackjackRoundRepository.findByIdAndAccountId(roundId, accountId)
                .orElseThrow(() -> new IllegalArgumentException("Blackjack round not found"));
        return BlackjackRoundView.from(round, walletTransactionRepository.getBalanceForAccount(accountId));
    }

    @Transactional(readOnly = true)
    public Page<BlackjackRoundView> getHistory(UUID accountId, Pageable pageable) {
        validateAccountId(accountId);
        if (pageable == null) {
            throw new IllegalArgumentException("pageable must not be null");
        }
        return blackjackRoundRepository.findByAccountIdOrderByCreatedAtDesc(accountId, pageable)
                .map(round -> BlackjackRoundView.from(round, null));
    }

    private BigDecimal resolveDealerTurnAndSettle(UUID accountId,
                                                  BlackjackRound round,
                                                  List<Card> deck,
                                                  List<Card> playerCards,
                                                  List<Card> dealerCards,
                                                  int startingDrawIndex,
                                                  String settlementBaseKey,
                                                  BigDecimal fallbackBalance) {
        int drawIndex = startingDrawIndex;
        // S17 rule: dealer hits while score < 17 and stands on all 17s (both hard and soft).
        while (BlackjackHandEvaluator.calculateScore(dealerCards) < DEALER_STAND_SCORE) {
            dealerCards.add(drawNextCard(deck, drawIndex++));
        }
        round.setNextDrawIndex(drawIndex);

        int playerScore = BlackjackHandEvaluator.calculateScore(playerCards);
        int dealerScore = BlackjackHandEvaluator.calculateScore(dealerCards);

        round.setState(BlackjackState.COMPLETED);
        round.setCompletedAt(Instant.now());

        if (dealerScore > BLACKJACK_SCORE) {
            BigDecimal payout = round.getTotalBet()
                    .multiply(WIN_PAYOUT_MULTIPLIER)
                    .setScale(AMOUNT_SCALE, RoundingMode.HALF_EVEN);
            round.setOutcome(BlackjackOutcome.DEALER_BUST);
            round.setPayout(payout);
            return gameSettlementService.creditWin(
                    accountId,
                    payout,
                    GameType.BLACKJACK,
                    round.getId(),
                    settlementBaseKey
            );
        }

        if (playerScore > dealerScore) {
            BigDecimal payout = round.getTotalBet()
                    .multiply(WIN_PAYOUT_MULTIPLIER)
                    .setScale(AMOUNT_SCALE, RoundingMode.HALF_EVEN);
            round.setOutcome(BlackjackOutcome.PLAYER_WIN);
            round.setPayout(payout);
            return gameSettlementService.creditWin(
                    accountId,
                    payout,
                    GameType.BLACKJACK,
                    round.getId(),
                    settlementBaseKey
            );
        }

        if (playerScore == dealerScore) {
            BigDecimal payout = round.getTotalBet().setScale(AMOUNT_SCALE, RoundingMode.HALF_EVEN);
            round.setOutcome(BlackjackOutcome.PUSH);
            round.setPayout(payout);
            return gameSettlementService.refundPush(
                    accountId,
                    payout,
                    GameType.BLACKJACK,
                    round.getId(),
                    settlementBaseKey
            );
        }

        round.setOutcome(BlackjackOutcome.DEALER_WIN);
        round.setPayout(ZERO_PAYOUT);
        return fallbackBalance != null
                ? fallbackBalance
                : walletTransactionRepository.getBalanceForAccount(accountId);
    }

    private void emitGameResolved(UUID accountId, BlackjackRound savedRound) {
        BlackjackOutcome outcome = savedRound.getOutcome();
        boolean won = outcome == BlackjackOutcome.PLAYER_BLACKJACK
                || outcome == BlackjackOutcome.PLAYER_WIN
                || outcome == BlackjackOutcome.DEALER_BUST;
        BigDecimal totalBet = savedRound.getTotalBet();
        BigDecimal payout = savedRound.getPayout();
        domainEventPublisher.recordGameResolved(new GameResolvedPayload(
                savedRound.getId(),
                accountId,
                GameType.BLACKJACK,
                totalBet,
                payout,
                payout.subtract(totalBet),
                won,
                outcome.name(),
                savedRound.getCompletedAt()
        ));
        casinoMetricsRegistry.recordBet(GameType.BLACKJACK, totalBet, outcome.name());
    }

    private static Card drawNextCard(List<Card> deck, int drawIndex) {
        if (drawIndex < 0 || drawIndex >= deck.size()) {
            throw new IllegalStateException("Deck exhausted at drawIndex=" + drawIndex);
        }
        return deck.get(drawIndex);
    }

    private static BigDecimal normalizeAndValidateBetAmount(BigDecimal betAmount) {
        if (betAmount == null || betAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("betAmount must be greater than 0");
        }
        BigDecimal normalized;
        try {
            normalized = betAmount.setScale(AMOUNT_SCALE, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("betAmount must have at most 4 decimal places", ex);
        }
        if (normalized.precision() - normalized.scale() > MAX_BET_INTEGER_DIGITS) {
            throw new IllegalArgumentException("betAmount must have at most 15 integer digits");
        }
        return normalized;
    }

    private static void validateAccountId(UUID accountId) {
        if (accountId == null) {
            throw new IllegalArgumentException("accountId must not be null");
        }
    }

    private static void validateRoundId(UUID roundId) {
        if (roundId == null) {
            throw new IllegalArgumentException("roundId must not be null");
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

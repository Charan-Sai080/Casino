package com.casino.core.game.blackjack;

import com.casino.core.domain.Account;
import com.casino.core.event.DomainEventPublisher;
import com.casino.core.event.GameResolvedPayload;
import com.casino.core.event.OutboxEvent;
import com.casino.core.event.OutboxEventRepository;
import com.casino.core.event.worker.DeadLetterEventRepository;
import com.casino.core.observability.CasinoMetricsRegistry;
import com.casino.core.ws.WebSocketPresenceService;
import com.casino.core.exception.InsufficientFundsException;
import com.casino.core.fairness.GameSeed;
import com.casino.core.fairness.GameSeedRepository;
import com.casino.core.fairness.ProvablyFairService;
import com.casino.core.fairness.SeedConsumption;
import com.casino.core.fairness.SeedService;
import com.casino.core.game.GameSettlementService;
import com.casino.core.game.GameType;
import com.casino.core.game.blackjack.dto.BlackjackActionRequest;
import com.casino.core.game.blackjack.dto.BlackjackRoundView;
import com.casino.core.game.blackjack.dto.StartBlackjackRequest;
import com.casino.core.game.card.Card;
import com.casino.core.game.card.CardView;
import com.casino.core.game.card.ProvablyFairDeckService;
import com.casino.core.game.card.Rank;
import com.casino.core.game.card.Suit;
import com.casino.core.repository.AccountRepository;
import com.casino.core.repository.WalletTransactionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlackjackGameEngineTest {

    private static final String TEST_SERVER_SEED = "a".repeat(64);
    private static final String TEST_SERVER_SEED_HASH = "b".repeat(64);
    private static final String TEST_CLIENT_SEED = "bj-player-seed-2026";

    private UUID accountId;
    private UUID seedId;
    private Account accountRef;
    private GameSeed seedRef;

    private List<String> executionOrder;
    private Map<UUID, BlackjackRound> roundsById;
    private List<BlackjackRound> orderedRounds;
    private BigDecimal currentWalletBalance;
    private int saveAndFlushCalls;

    private RecordingSettlementService settlementService;
    private RecordingSeedService seedService;
    private StubDeckService deckService;
    private RecordingDomainEventPublisher domainEventPublisher;
    private BlackjackGameEngine engine;

    @BeforeEach
    void setUp() throws Exception {
        accountId = UUID.randomUUID();
        seedId = UUID.randomUUID();

        accountRef = new Account();
        setField(accountRef, "id", accountId);

        seedRef = new GameSeed();
        seedRef.setId(seedId);

        executionOrder = new ArrayList<>();
        roundsById = new HashMap<>();
        orderedRounds = new ArrayList<>();
        currentWalletBalance = new BigDecimal("1000.0000");
        saveAndFlushCalls = 0;

        settlementService = new RecordingSettlementService(executionOrder);
        seedService = new RecordingSeedService(executionOrder, seedId);
        deckService = new StubDeckService();
        domainEventPublisher = new RecordingDomainEventPublisher();

        AccountRepository accountRepository = (AccountRepository) Proxy.newProxyInstance(
                AccountRepository.class.getClassLoader(),
                new Class<?>[]{AccountRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getReferenceById" -> {
                        if (accountId.equals(args[0])) {
                            yield accountRef;
                        }
                        throw new IllegalArgumentException("Unknown account: " + args[0]);
                    }
                    case "findByIdForUpdate" -> {
                        executionOrder.add("LOCK_ACCOUNT");
                        yield accountId.equals(args[0]) ? Optional.of(accountRef) : Optional.empty();
                    }
                    default -> throw new UnsupportedOperationException("Unexpected AccountRepository call: " + method.getName());
                }
        );

        GameSeedRepository gameSeedRepository = (GameSeedRepository) Proxy.newProxyInstance(
                GameSeedRepository.class.getClassLoader(),
                new Class<?>[]{GameSeedRepository.class},
                (proxy, method, args) -> {
                    if ("getReferenceById".equals(method.getName()) && seedId.equals(args[0])) {
                        return seedRef;
                    }
                    throw new UnsupportedOperationException("Unexpected GameSeedRepository call: " + method.getName());
                }
        );

        WalletTransactionRepository walletTransactionRepository = (WalletTransactionRepository) Proxy.newProxyInstance(
                WalletTransactionRepository.class.getClassLoader(),
                new Class<?>[]{WalletTransactionRepository.class},
                (proxy, method, args) -> {
                    if ("getBalanceForAccount".equals(method.getName())) {
                        return currentWalletBalance;
                    }
                    throw new UnsupportedOperationException("Unexpected WalletTransactionRepository call: " + method.getName());
                }
        );

        BlackjackRoundRepository roundRepository = (BlackjackRoundRepository) Proxy.newProxyInstance(
                BlackjackRoundRepository.class.getClassLoader(),
                new Class<?>[]{BlackjackRoundRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "existsByAccountIdAndState" -> {
                        executionOrder.add("CHECK_ACTIVE_ROUND");
                        UUID queryAccountId = (UUID) args[0];
                        BlackjackState queryState = (BlackjackState) args[1];
                        yield orderedRounds.stream()
                                .anyMatch(r -> r.getAccount() != null
                                        && queryAccountId.equals(r.getAccount().getId())
                                        && r.getState() == queryState);
                    }
                    case "saveAndFlush" -> {
                        executionOrder.add("SAVE_AND_FLUSH_ROUND");
                        saveAndFlushCalls++;
                        BlackjackRound round = (BlackjackRound) args[0];
                        Instant now = Instant.now();
                        if (round.getCreatedAt() == null) {
                            round.setCreatedAt(now);
                        }
                        round.setUpdatedAt(now);
                        if (!roundsById.containsKey(round.getId())) {
                            orderedRounds.add(0, round);
                        }
                        roundsById.put(round.getId(), round);
                        yield round;
                    }
                    case "findByIdAndAccountIdForUpdate" -> {
                        executionOrder.add("LOCK_ROUND");
                        UUID queryRoundId = (UUID) args[0];
                        UUID queryAccountId = (UUID) args[1];
                        yield Optional.ofNullable(roundsById.get(queryRoundId))
                                .filter(r -> r.getAccount() != null && queryAccountId.equals(r.getAccount().getId()));
                    }
                    case "findByIdAndAccountId" -> {
                        UUID queryRoundId = (UUID) args[0];
                        UUID queryAccountId = (UUID) args[1];
                        yield Optional.ofNullable(roundsById.get(queryRoundId))
                                .filter(r -> r.getAccount() != null && queryAccountId.equals(r.getAccount().getId()));
                    }
                    case "findFirstByAccountIdAndStateOrderByCreatedAtDesc" -> {
                        UUID queryAccountId = (UUID) args[0];
                        BlackjackState queryState = (BlackjackState) args[1];
                        yield orderedRounds.stream()
                                .filter(r -> r.getAccount() != null
                                        && queryAccountId.equals(r.getAccount().getId())
                                        && r.getState() == queryState)
                                .findFirst();
                    }
                    case "findByAccountIdOrderByCreatedAtDesc" -> {
                        UUID queryAccountId = (UUID) args[0];
                        Pageable pageable = (Pageable) args[1];
                        List<BlackjackRound> filtered = orderedRounds.stream()
                                .filter(r -> r.getAccount() != null && queryAccountId.equals(r.getAccount().getId()))
                                .toList();
                        int start = (int) Math.min(pageable.getOffset(), filtered.size());
                        int end = Math.min(start + pageable.getPageSize(), filtered.size());
                        yield new PageImpl<>(filtered.subList(start, end), pageable, filtered.size());
                    }
                    default -> throw new UnsupportedOperationException("Unexpected BlackjackRoundRepository call: " + method.getName());
                }
        );

        OutboxEventRepository outboxRepo = (OutboxEventRepository) Proxy.newProxyInstance(
                OutboxEventRepository.class.getClassLoader(),
                new Class<?>[]{OutboxEventRepository.class},
                (proxy, method, args) -> "countByStatus".equals(method.getName()) ? 0L : null
        );
        DeadLetterEventRepository dlqRepo = (DeadLetterEventRepository) Proxy.newProxyInstance(
                DeadLetterEventRepository.class.getClassLoader(),
                new Class<?>[]{DeadLetterEventRepository.class},
                (proxy, method, args) -> "count".equals(method.getName()) ? 0L : null
        );
        CasinoMetricsRegistry metricsRegistry = new CasinoMetricsRegistry(
                new WebSocketPresenceService(),
                outboxRepo,
                dlqRepo
        );

        engine = new BlackjackGameEngine(
                settlementService,
                seedService,
                deckService,
                roundRepository,
                accountRepository,
                gameSeedRepository,
                walletTransactionRepository,
                domainEventPublisher,
                metricsRegistry
        );
    }

    @Test
    void startRoundNaturalPlayerBlackjackPaysThreeToTwoAndRevealsDealerCards() {
        deckService.setTopCards("AS", "9H", "KD", "8C");

        BlackjackRoundView view = engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("100.00")), "  idem-bj-nat  ");

        assertEquals(BlackjackState.COMPLETED, view.state());
        assertEquals(BlackjackOutcome.PLAYER_BLACKJACK, view.outcome());
        assertEquals(new BigDecimal("100.0000"), view.initialBet());
        assertEquals(new BigDecimal("100.0000"), view.totalBet());
        assertEquals(new BigDecimal("250.0000"), view.payout());
        assertEquals(new BigDecimal("1150.0000"), view.newBalance());
        assertEquals(21, view.playerScore());
        assertEquals(17, view.dealerScore());
        assertEquals(2, view.dealerCards().size());
        assertFalse(view.dealerCards().get(1).hidden());
        assertEquals("8C", view.dealerCards().get(1).code());
        assertFalse(view.canHit());
        assertFalse(view.canStand());
        assertFalse(view.canDoubleDown());
        assertNotNull(view.completedAt());
        assertEquals(List.of("DEBIT_BET", "CHECK_ACTIVE_ROUND", "CONSUME_NONCE", "CREDIT_WIN", "SAVE_AND_FLUSH_ROUND"), executionOrder);
        assertEquals("idem-bj-nat", settlementService.lastCreditIdempotencyKey);
    }

    @Test
    void startRoundMutualNaturalBlackjackLosesBetOnPush() {
        deckService.setTopCards("AS", "AD", "KC", "TH");

        BlackjackRoundView view = engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("50")), "idem-mutual-bj");

        assertEquals(BlackjackState.COMPLETED, view.state());
        assertEquals(BlackjackOutcome.PUSH, view.outcome());
        assertEquals(new BigDecimal("0.0000"), view.payout());
        assertEquals(new BigDecimal("950.0000"), view.newBalance());
        assertEquals(21, view.playerScore());
        assertEquals(21, view.dealerScore());
        assertFalse(view.dealerCards().get(1).hidden());
        assertEquals(List.of("DEBIT_BET", "CHECK_ACTIVE_ROUND", "CONSUME_NONCE", "SAVE_AND_FLUSH_ROUND"), executionOrder);
        assertEquals(0, settlementService.refundCalls);
    }

    @Test
    void startRoundDealerNaturalBlackjackResolvesDealerWinWithoutCredit() {
        deckService.setTopCards("9S", "AC", "8D", "KH");

        BlackjackRoundView view = engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("40.00")), "idem-dealer-nat");

        assertEquals(BlackjackState.COMPLETED, view.state());
        assertEquals(BlackjackOutcome.DEALER_WIN, view.outcome());
        assertEquals(new BigDecimal("0.0000"), view.payout());
        assertEquals(new BigDecimal("960.0000"), view.newBalance());
        assertEquals(17, view.playerScore());
        assertEquals(21, view.dealerScore());
        assertFalse(view.dealerCards().get(1).hidden());
        assertEquals(0, settlementService.creditCalls);
        assertEquals(0, settlementService.refundCalls);
    }

    @Test
    void masksDealerHoleCardAndExposesOnlyUpcardScoreUntilCompleted() {
        deckService.setTopCards("8S", "AC", "7D", "9S", "9H");

        BlackjackRoundView active = engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("25.00")), "idem-mask");

        assertEquals(BlackjackState.PLAYER_TURN, active.state());
        assertNull(active.outcome());
        assertEquals(15, active.playerScore());
        assertEquals(2, active.dealerCards().size());
        assertEquals("AC", active.dealerCards().get(0).code());
        assertFalse(active.dealerCards().get(0).hidden());
        assertEquals(CardView.HIDDEN_CODE, active.dealerCards().get(1).code());
        assertNull(active.dealerCards().get(1).rank());
        assertNull(active.dealerCards().get(1).suit());
        assertTrue(active.dealerCards().get(1).hidden());
        assertEquals(11, active.dealerScore());
        assertTrue(active.canHit());
        assertTrue(active.canStand());
        assertTrue(active.canDoubleDown());

        BlackjackRoundView busted = engine.performAction(
                accountId,
                active.roundId(),
                new BlackjackActionRequest(BlackjackAction.HIT),
                "act-bust"
        );

        assertEquals(BlackjackState.COMPLETED, busted.state());
        assertEquals(BlackjackOutcome.PLAYER_BUST, busted.outcome());
        assertEquals(24, busted.playerScore());
        assertEquals(20, busted.dealerScore());
        assertFalse(busted.dealerCards().get(1).hidden());
        assertEquals("9S", busted.dealerCards().get(1).code());
        assertEquals(List.of(BlackjackAction.HIT), busted.actions());
        assertFalse(busted.canHit());
        assertFalse(busted.canStand());
        assertFalse(busted.canDoubleDown());
    }

    @Test
    void hitLessThan21StaysInPlayerTurnAndHitTo21AutoRunsDealerS17() {
        // Player: 6S + 9D = 15. Hit #1 -> 2C (17). Hit #2 -> 4H (21).
        // Dealer: 8C + 8H = 16 -> draws 3S = 19 (S17 stands). Player wins 21 vs 19!
        deckService.setTopCards("6S", "8C", "9D", "8H", "2C", "4H", "3S");

        BlackjackRoundView started = engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("100.00")), "idem-hit-21");
        assertEquals(15, started.playerScore());

        BlackjackRoundView afterFirstHit = engine.performAction(
                accountId,
                started.roundId(),
                new BlackjackActionRequest(BlackjackAction.HIT),
                "act-hit-1"
        );
        assertEquals(BlackjackState.PLAYER_TURN, afterFirstHit.state());
        assertEquals(17, afterFirstHit.playerScore());
        assertTrue(afterFirstHit.canHit());
        assertTrue(afterFirstHit.canStand());
        assertFalse(afterFirstHit.canDoubleDown(), "DOUBLE_DOWN must be disabled after hitting");
        assertTrue(afterFirstHit.dealerCards().get(1).hidden());

        BlackjackRoundView afterSecondHit = engine.performAction(
                accountId,
                started.roundId(),
                new BlackjackActionRequest(BlackjackAction.HIT),
                "act-hit-2"
        );
        assertEquals(BlackjackState.COMPLETED, afterSecondHit.state());
        assertEquals(BlackjackOutcome.PLAYER_WIN, afterSecondHit.outcome());
        assertEquals(21, afterSecondHit.playerScore());
        assertEquals(19, afterSecondHit.dealerScore());
        assertEquals(new BigDecimal("200.0000"), afterSecondHit.payout());
        assertEquals(new BigDecimal("1100.0000"), afterSecondHit.newBalance());
        assertEquals(List.of(BlackjackAction.HIT, BlackjackAction.HIT), afterSecondHit.actions());
    }

    @Test
    void standFollowsS17RulesForSoftSixteenAndSoftSeventeen() {
        // Dealer has A + 5 (soft 16) -> must hit. Draws K -> hard 16 -> must hit. Draws 2 -> 18 -> stands.
        // Player has 10 + 9 = 19 -> PLAYER_WIN.
        deckService.setTopCards("TS", "AC", "9D", "5H", "KH", "2C");

        BlackjackRoundView started = engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("50.00")), "idem-s17-hit");
        BlackjackRoundView resolved = engine.performAction(
                accountId,
                started.roundId(),
                new BlackjackActionRequest(BlackjackAction.STAND),
                "act-stand-1"
        );

        assertEquals(BlackjackState.COMPLETED, resolved.state());
        assertEquals(BlackjackOutcome.PLAYER_WIN, resolved.outcome());
        assertEquals(4, resolved.dealerCards().size());
        assertEquals(18, resolved.dealerScore());
        assertEquals(new BigDecimal("100.0000"), resolved.payout());

        // Second round: Dealer has A + 6 (soft 17) -> must STAND under S17, even though next card would improve!
        // Player has 10 + 8 = 18 -> PLAYER_WIN against dealer's 17.
        executionOrder.clear();
        deckService.setTopCards("TS", "AC", "8D", "6H", "4S");
        BlackjackRoundView soft17Started = engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("50.00")), "idem-s17-stand");
        BlackjackRoundView soft17Resolved = engine.performAction(
                accountId,
                soft17Started.roundId(),
                new BlackjackActionRequest(BlackjackAction.STAND),
                "act-stand-2"
        );

        assertEquals(BlackjackState.COMPLETED, soft17Resolved.state());
        assertEquals(BlackjackOutcome.PLAYER_WIN, soft17Resolved.outcome());
        assertEquals(2, soft17Resolved.dealerCards().size(), "Dealer must stand on soft 17");
        assertEquals(17, soft17Resolved.dealerScore());
    }

    @Test
    void standHandlesDealerBustDealerWinAndPush() {
        // 1. Dealer Bust: Dealer 10 + 6 = 16 -> draws 9 -> 25 (DEALER_BUST)
        deckService.setTopCards("TS", "TC", "7D", "6H", "9S");
        BlackjackRoundView bustRound = engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("100.00")), "idem-dbust");
        BlackjackRoundView bustResult = engine.performAction(accountId, bustRound.roundId(), new BlackjackActionRequest(BlackjackAction.STAND), "act-dbust");
        assertEquals(BlackjackOutcome.DEALER_BUST, bustResult.outcome());
        assertEquals(25, bustResult.dealerScore());
        assertEquals(new BigDecimal("200.0000"), bustResult.payout());

        // 2. Dealer Win: Player 17 vs Dealer 20
        deckService.setTopCards("TS", "TC", "7D", "QH");
        BlackjackRoundView dWinRound = engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("100.00")), "idem-dwin");
        BlackjackRoundView dWinResult = engine.performAction(accountId, dWinRound.roundId(), new BlackjackActionRequest(BlackjackAction.STAND), "act-dwin");
        assertEquals(BlackjackOutcome.DEALER_WIN, dWinResult.outcome());
        assertEquals(new BigDecimal("0.0000"), dWinResult.payout());

        // 3. Push: Player 18 vs Dealer 18 -> Push loses bet
        deckService.setTopCards("TS", "TC", "8D", "8H");
        BlackjackRoundView pushRound = engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("100.00")), "idem-push");
        BlackjackRoundView pushResult = engine.performAction(accountId, pushRound.roundId(), new BlackjackActionRequest(BlackjackAction.STAND), "act-push");
        assertEquals(BlackjackOutcome.PUSH, pushResult.outcome());
        assertEquals(new BigDecimal("0.0000"), pushResult.payout());
    }

    @Test
    void doubleDownDebitsExtraBetDrawsOneCardResolvesAndRejectsAfterHit() {
        // Player: 5S + 6D = 11. Double draws TC -> 21. Dealer: 9C + 8H = 17.
        deckService.setTopCards("5S", "9C", "6D", "8H", "TC");

        BlackjackRoundView started = engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("100.00")), "idem-dd-win");
        executionOrder.clear();

        BlackjackRoundView doubled = engine.performAction(
                accountId,
                started.roundId(),
                new BlackjackActionRequest(BlackjackAction.DOUBLE_DOWN),
                "act-dd-1"
        );

        assertEquals(BlackjackState.COMPLETED, doubled.state());
        assertEquals(BlackjackOutcome.PLAYER_WIN, doubled.outcome());
        assertTrue(doubled.doubled());
        assertEquals(new BigDecimal("100.0000"), doubled.initialBet());
        assertEquals(new BigDecimal("200.0000"), doubled.totalBet());
        assertEquals(new BigDecimal("400.0000"), doubled.payout());
        assertEquals(new BigDecimal("1200.0000"), doubled.newBalance());
        assertEquals(List.of(BlackjackAction.DOUBLE_DOWN), doubled.actions());
        assertEquals(List.of("LOCK_ACCOUNT", "LOCK_ROUND", "DEBIT_BET", "CREDIT_WIN", "SAVE_AND_FLUSH_ROUND"), executionOrder);
        assertEquals("act-dd-1", settlementService.lastDebitIdempotencyKey);
        assertEquals("act-dd-1", settlementService.lastCreditIdempotencyKey);

        // Second round: HIT then attempt DOUBLE_DOWN -> rejected with IllegalStateException
        deckService.setTopCards("5S", "9C", "6D", "8H", "2C", "TC");
        BlackjackRoundView second = engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("50.00")), "idem-dd-reject");
        engine.performAction(accountId, second.roundId(), new BlackjackActionRequest(BlackjackAction.HIT), "act-hit-first");

        assertThrows(IllegalStateException.class, () -> engine.performAction(
                accountId,
                second.roundId(),
                new BlackjackActionRequest(BlackjackAction.DOUBLE_DOWN),
                "act-dd-after-hit"
        ));
    }

    @Test
    void doubleDownHandlesPlayerBustPushAndInsufficientFunds() {
        // 1. DOUBLE_DOWN bust: Player 9S + 8D = 17, draws 8C -> 25 (PLAYER_BUST)
        deckService.setTopCards("9S", "9C", "8D", "7H", "8C");
        BlackjackRoundView bustRound = engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("100.00")), "idem-dd-bust");
        executionOrder.clear();

        BlackjackRoundView busted = engine.performAction(
                accountId,
                bustRound.roundId(),
                new BlackjackActionRequest(BlackjackAction.DOUBLE_DOWN),
                "act-dd-bust"
        );
        assertEquals(BlackjackState.COMPLETED, busted.state());
        assertEquals(BlackjackOutcome.PLAYER_BUST, busted.outcome());
        assertTrue(busted.doubled());
        assertEquals(new BigDecimal("200.0000"), busted.totalBet());
        assertEquals(new BigDecimal("0.0000"), busted.payout());
        assertEquals(new BigDecimal("800.0000"), busted.newBalance());
        assertEquals(List.of("LOCK_ACCOUNT", "LOCK_ROUND", "DEBIT_BET", "SAVE_AND_FLUSH_ROUND"), executionOrder);

        // 2. DOUBLE_DOWN push: Player 5S + 4D = 9, draws 8C -> 17 vs Dealer 9C + 8H = 17 -> PUSH (bet lost)
        deckService.setTopCards("5S", "9C", "4D", "8H", "8C");
        BlackjackRoundView pushRound = engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("100.00")), "idem-dd-push");
        int refundsBefore = settlementService.refundCalls;

        BlackjackRoundView pushed = engine.performAction(
                accountId,
                pushRound.roundId(),
                new BlackjackActionRequest(BlackjackAction.DOUBLE_DOWN),
                "act-dd-push"
        );
        assertEquals(BlackjackState.COMPLETED, pushed.state());
        assertEquals(BlackjackOutcome.PUSH, pushed.outcome());
        assertTrue(pushed.doubled());
        assertEquals(new BigDecimal("200.0000"), pushed.totalBet());
        assertEquals(new BigDecimal("0.0000"), pushed.payout());
        assertEquals(new BigDecimal("600.0000"), pushed.newBalance());
        assertEquals(refundsBefore, settlementService.refundCalls);

        // 3. DOUBLE_DOWN insufficient funds leaves round unchanged in PLAYER_TURN
        deckService.setTopCards("5S", "9C", "6D", "8H", "TC");
        BlackjackRoundView noFundsRound = engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("100.00")), "idem-dd-nofunds");
        int savesBeforeFail = saveAndFlushCalls;
        settlementService.throwInsufficientFundsOnDebit = true;

        assertThrows(InsufficientFundsException.class, () -> engine.performAction(
                accountId,
                noFundsRound.roundId(),
                new BlackjackActionRequest(BlackjackAction.DOUBLE_DOWN),
                "act-dd-nofunds"
        ));

        BlackjackRound persisted = roundsById.get(noFundsRound.roundId());
        assertEquals(BlackjackState.PLAYER_TURN, persisted.getState());
        assertFalse(persisted.isDoubled());
        assertEquals(new BigDecimal("100.0000"), persisted.getTotalBet());
        assertEquals(2, persisted.getPlayerCardList().size());
        assertEquals(savesBeforeFail, saveAndFlushCalls);
    }

    @Test
    void enforcesSingleActiveRoundAndRejectsActionOnCompletedRound() {
        deckService.setTopCards("5S", "9C", "6D", "8H", "TC");
        BlackjackRoundView active = engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("50.00")), "idem-active-1");
        int noncesBeforeSecondStart = seedService.consumeCalls;

        assertThrows(IllegalStateException.class,
                () -> engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("50.00")), "idem-active-2"));
        assertEquals(noncesBeforeSecondStart, seedService.consumeCalls, "Must not consume nonce when active round exists");

        BlackjackRoundView completed = engine.performAction(
                accountId,
                active.roundId(),
                new BlackjackActionRequest(BlackjackAction.STAND),
                "act-finish"
        );
        assertEquals(BlackjackState.COMPLETED, completed.state());

        assertThrows(IllegalStateException.class, () -> engine.performAction(
                accountId,
                active.roundId(),
                new BlackjackActionRequest(BlackjackAction.HIT),
                "act-after-complete"
        ));
    }

    @Test
    void replaysSameLastActionIdempotencyKeyWithoutMutatingOrSettlingAgain() {
        deckService.setTopCards("TS", "9C", "8D", "8H");
        BlackjackRoundView started = engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("100.00")), "idem-replay-start");

        BlackjackRoundView resolved = engine.performAction(
                accountId,
                started.roundId(),
                new BlackjackActionRequest(BlackjackAction.STAND),
                "act-replay-key"
        );
        assertEquals(BlackjackState.COMPLETED, resolved.state());
        assertEquals(BlackjackOutcome.PLAYER_WIN, resolved.outcome());

        int savesBeforeReplay = saveAndFlushCalls;
        int creditsBeforeReplay = settlementService.creditCalls;
        executionOrder.clear();

        BlackjackRoundView replayed = engine.performAction(
                accountId,
                started.roundId(),
                new BlackjackActionRequest(BlackjackAction.STAND),
                "  act-replay-key  "
        );

        assertEquals(resolved.roundId(), replayed.roundId());
        assertEquals(BlackjackState.COMPLETED, replayed.state());
        assertEquals(BlackjackOutcome.PLAYER_WIN, replayed.outcome());
        assertEquals(new BigDecimal("200.0000"), replayed.payout());
        assertEquals(savesBeforeReplay, saveAndFlushCalls);
        assertEquals(creditsBeforeReplay, settlementService.creditCalls);
        assertEquals(List.of("LOCK_ACCOUNT", "LOCK_ROUND"), executionOrder);
    }

    @Test
    void insufficientFundsOnStartRoundAbortsBeforeConsumingNonceOrSavingRound() {
        settlementService.throwInsufficientFundsOnDebit = true;

        assertThrows(InsufficientFundsException.class,
                () -> engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("5000.00")), "idem-no-funds"));

        assertEquals(List.of("DEBIT_BET"), executionOrder);
        assertEquals(0, seedService.consumeCalls);
        assertEquals(0, saveAndFlushCalls);
        assertTrue(roundsById.isEmpty());
    }

    @Test
    void queryMethodsReturnActiveRoundSpecificRoundAndHistoryWithNullBalance() {
        deckService.setTopCards("5S", "9C", "6D", "8H");
        BlackjackRoundView active = engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("25.00")), "idem-q1");

        Optional<BlackjackRoundView> fetchedActive = engine.getActiveRound(accountId);
        assertTrue(fetchedActive.isPresent());
        assertEquals(active.roundId(), fetchedActive.get().roundId());
        assertEquals(currentWalletBalance, fetchedActive.get().newBalance());
        assertTrue(fetchedActive.get().dealerCards().get(1).hidden());

        BlackjackRoundView fetchedById = engine.getRound(accountId, active.roundId());
        assertEquals(active.roundId(), fetchedById.roundId());

        Page<BlackjackRoundView> history = engine.getHistory(accountId, PageRequest.of(0, 10));
        assertEquals(1, history.getTotalElements());
        assertNull(history.getContent().get(0).newBalance());

        assertThrows(IllegalArgumentException.class, () -> engine.getRound(accountId, UUID.randomUUID()));
    }

    @Test
    void validatesBetScaleIntegerDigitsAndIdempotencyKeyLengthBeforeAcquiringLocks() {
        assertThrows(IllegalArgumentException.class,
                () -> engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("10.12345")), "k"));
        assertThrows(IllegalArgumentException.class,
                () -> engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("1000000000000000.0000")), "k"));
        assertThrows(IllegalArgumentException.class,
                () -> engine.startRound(accountId, new StartBlackjackRequest(BigDecimal.ZERO), "k"));
        assertThrows(IllegalArgumentException.class,
                () -> engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("10.00")), "k".repeat(129)));
        assertThrows(IllegalArgumentException.class,
                () -> engine.performAction(accountId, UUID.randomUUID(), new BlackjackActionRequest(BlackjackAction.HIT), "k".repeat(129)));

        assertTrue(executionOrder.isEmpty());
        assertEquals(0, settlementService.debitCalls);
        assertEquals(0, seedService.consumeCalls);
    }

    @Test
    void acceptsMax15IntegerDigitsAnd4FractionDigitsBet() {
        currentWalletBalance = new BigDecimal("9999999999999999.0000");
        deckService.setTopCards("5S", "9C", "6D", "8H");
        BigDecimal maxBet = new BigDecimal("999999999999999.9999");

        BlackjackRoundView view = engine.startRound(accountId, new StartBlackjackRequest(maxBet), "idem-max-bet");

        assertEquals(maxBet, view.initialBet());
        assertEquals(1, settlementService.debitCalls);
    }

    @Test
    void emitsGameResolvedOnlyOnCompletedRoundsAndNotDuringPlayerTurn() {
        // Player: TS + 9C = 19, Dealer: 9H + 7D = 16 -> draws 2C = 18 on STAND (PLAYER_WIN)
        deckService.setTopCards("TS", "9H", "9C", "7D", "2C");

        BlackjackRoundView started = engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("100.00")), "emit-start");
        assertEquals(BlackjackState.PLAYER_TURN, started.state());
        assertTrue(domainEventPublisher.recordedPayloads.isEmpty(), "PLAYER_TURN must not emit GameResolved");

        BlackjackRoundView stood = engine.performAction(
                accountId,
                started.roundId(),
                new BlackjackActionRequest(BlackjackAction.STAND),
                "emit-stand"
        );
        assertEquals(BlackjackState.COMPLETED, stood.state());
        assertEquals(BlackjackOutcome.PLAYER_WIN, stood.outcome());
        assertEquals(1, domainEventPublisher.recordedPayloads.size());

        GameResolvedPayload payload = domainEventPublisher.recordedPayloads.get(0);
        assertEquals(started.roundId(), payload.roundId());
        assertEquals(accountId, payload.accountId());
        assertEquals(GameType.BLACKJACK, payload.gameType());
        assertEquals(new BigDecimal("100.0000"), payload.betAmount());
        assertEquals(new BigDecimal("200.0000"), payload.payout());
        assertEquals(new BigDecimal("100.0000"), payload.netProfit());
        assertTrue(payload.won());
        assertEquals("PLAYER_WIN", payload.outcome());
        assertNotNull(payload.settledAt());
    }

    @Test
    void startRoundEmitsImmediatelyOnNaturalBlackjackAndPush() {
        deckService.setTopCards("AS", "9H", "KD", "8C");
        BlackjackRoundView bjView = engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("100.00")), "emit-bj");
        assertEquals(BlackjackOutcome.PLAYER_BLACKJACK, bjView.outcome());
        assertEquals(1, domainEventPublisher.recordedPayloads.size());
        GameResolvedPayload bjPayload = domainEventPublisher.recordedPayloads.get(0);
        assertTrue(bjPayload.won());
        assertEquals(new BigDecimal("250.0000"), bjPayload.payout());
        assertEquals(new BigDecimal("150.0000"), bjPayload.netProfit());
        assertEquals("PLAYER_BLACKJACK", bjPayload.outcome());

        deckService.setTopCards("AS", "AH", "KD", "QC");
        BlackjackRoundView pushView = engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("100.00")), "emit-push");
        assertEquals(BlackjackOutcome.PUSH, pushView.outcome());
        assertEquals(2, domainEventPublisher.recordedPayloads.size());
        GameResolvedPayload pushPayload = domainEventPublisher.recordedPayloads.get(1);
        assertFalse(pushPayload.won());
        assertEquals(new BigDecimal("0.0000"), pushPayload.payout());
        assertEquals(new BigDecimal("-100.0000"), pushPayload.netProfit());
        assertEquals("PUSH", pushPayload.outcome());
    }

    @Test
    void doubleDownEmitsWithDoubledTotalBetOnCompletion() {
        // Player: 5S + 6C = 11, Dealer: 9H + 8D = 17, Double draws TD = 21 (PLAYER_WIN on 200 totalBet)
        deckService.setTopCards("5S", "9H", "6C", "8D", "TD");
        BlackjackRoundView started = engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("100.00")), "emit-dd-start");
        assertTrue(domainEventPublisher.recordedPayloads.isEmpty());

        BlackjackRoundView doubled = engine.performAction(
                accountId,
                started.roundId(),
                new BlackjackActionRequest(BlackjackAction.DOUBLE_DOWN),
                "emit-dd-action"
        );
        assertEquals(BlackjackState.COMPLETED, doubled.state());
        assertEquals(BlackjackOutcome.PLAYER_WIN, doubled.outcome());
        assertEquals(1, domainEventPublisher.recordedPayloads.size());

        GameResolvedPayload payload = domainEventPublisher.recordedPayloads.get(0);
        assertEquals(new BigDecimal("200.0000"), payload.betAmount());
        assertEquals(new BigDecimal("400.0000"), payload.payout());
        assertEquals(new BigDecimal("200.0000"), payload.netProfit());
        assertTrue(payload.won());
        assertEquals("PLAYER_WIN", payload.outcome());
    }

    @Test
    void splitPairPlaysBothHandsAndSettlesIndependently() {
        // Player dealt 8S, 8D; Dealer dealt 9C, 8H (17).
        // Split draws: Hand1 gets TC (18), Hand2 gets 6C (14 -> stands vs 17 -> loses).
        // Hand1 (18) beats Dealer (17) -> wins 200; Hand2 (14) loses -> 0. Total payout = 200.
        deckService.setTopCards("8S", "9C", "8D", "8H", "TC", "6C");
        BlackjackRoundView started = engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("100.00")), "idem-split-start");
        assertTrue(started.canSplit());
        assertTrue(started.canSurrender());

        BlackjackRoundView splitView = engine.performAction(accountId, started.roundId(), new BlackjackActionRequest(BlackjackAction.SPLIT), "act-split");
        assertTrue(splitView.split());
        assertEquals(0, splitView.activeHandIndex());
        assertEquals(18, splitView.playerScore());
        assertEquals(14, splitView.splitPlayerScore());
        assertEquals(new BigDecimal("200.0000"), splitView.totalBet());
        assertEquals(new BigDecimal("800.0000"), splitView.newBalance());
        assertFalse(splitView.canSplit());
        assertFalse(splitView.canSurrender());

        // Stand Hand 1 -> advances to Hand 2
        BlackjackRoundView hand2Turn = engine.performAction(accountId, started.roundId(), new BlackjackActionRequest(BlackjackAction.STAND), "act-split-stand-1");
        assertEquals(BlackjackState.PLAYER_TURN, hand2Turn.state());
        assertEquals(1, hand2Turn.activeHandIndex());

        // Stand Hand 2 -> settles both hands against Dealer 17
        BlackjackRoundView settled = engine.performAction(accountId, started.roundId(), new BlackjackActionRequest(BlackjackAction.STAND), "act-split-stand-2");
        assertEquals(BlackjackState.COMPLETED, settled.state());
        assertEquals(BlackjackOutcome.PLAYER_WIN, settled.outcome());
        assertEquals(new BigDecimal("200.0000"), settled.payout());
        assertEquals(new BigDecimal("1000.0000"), settled.newBalance());
    }

    @Test
    void surrenderReturnsHalfBetAndCompletesRound() {
        deckService.setTopCards("TS", "AC", "6D", "8H");
        BlackjackRoundView started = engine.startRound(accountId, new StartBlackjackRequest(new BigDecimal("100.00")), "idem-surrender-start");
        assertFalse(started.canSplit());
        assertTrue(started.canSurrender());

        BlackjackRoundView surrendered = engine.performAction(accountId, started.roundId(), new BlackjackActionRequest(BlackjackAction.SURRENDER), "act-surrender");
        assertEquals(BlackjackState.COMPLETED, surrendered.state());
        assertEquals(BlackjackOutcome.SURRENDER, surrendered.outcome());
        assertEquals(new BigDecimal("50.0000"), surrendered.payout());
        assertEquals(new BigDecimal("950.0000"), surrendered.newBalance());
    }

    private static void setField(Object target, String fieldName, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }

    private class RecordingSettlementService extends GameSettlementService {
        private final List<String> executionOrder;
        private boolean throwInsufficientFundsOnDebit;
        private int debitCalls;
        private int creditCalls;
        private int refundCalls;
        private String lastDebitIdempotencyKey;
        private String lastCreditIdempotencyKey;
        private String lastRefundIdempotencyKey;

        RecordingSettlementService(List<String> executionOrder) {
            super(null);
            this.executionOrder = executionOrder;
        }

        @Override
        public BigDecimal debitBet(UUID accountId,
                                   BigDecimal betAmount,
                                   GameType gameType,
                                   UUID roundId,
                                   String idempotencyKey) {
            executionOrder.add("DEBIT_BET");
            debitCalls++;
            lastDebitIdempotencyKey = idempotencyKey;
            if (throwInsufficientFundsOnDebit) {
                throw new InsufficientFundsException("Insufficient funds");
            }
            currentWalletBalance = currentWalletBalance.subtract(betAmount);
            return currentWalletBalance;
        }

        @Override
        public BigDecimal creditWin(UUID accountId,
                                    BigDecimal payout,
                                    GameType gameType,
                                    UUID roundId,
                                    String baseIdempotencyKey) {
            executionOrder.add("CREDIT_WIN");
            creditCalls++;
            lastCreditIdempotencyKey = baseIdempotencyKey;
            currentWalletBalance = currentWalletBalance.add(payout);
            return currentWalletBalance;
        }

        @Override
        public BigDecimal refundPush(UUID accountId,
                                     BigDecimal amount,
                                     GameType gameType,
                                     UUID roundId,
                                     String baseIdempotencyKey) {
            executionOrder.add("REFUND_PUSH");
            refundCalls++;
            lastRefundIdempotencyKey = baseIdempotencyKey;
            currentWalletBalance = currentWalletBalance.add(amount);
            return currentWalletBalance;
        }
    }

    private static class RecordingSeedService extends SeedService {
        private final List<String> executionOrder;
        private final UUID seedId;
        private long nextNonce = 0L;
        private int consumeCalls;

        RecordingSeedService(List<String> executionOrder, UUID seedId) {
            super(null, null, null);
            this.executionOrder = executionOrder;
            this.seedId = seedId;
        }

        @Override
        public SeedConsumption consumeNextNonce(UUID accountId) {
            executionOrder.add("CONSUME_NONCE");
            consumeCalls++;
            return new SeedConsumption(
                    seedId,
                    TEST_SERVER_SEED,
                    TEST_SERVER_SEED_HASH,
                    TEST_CLIENT_SEED,
                    nextNonce++
            );
        }
    }

    private static class StubDeckService extends ProvablyFairDeckService {
        private List<Card> nextDeck = buildOrderedDeck(List.of());

        StubDeckService() {
            super(new ProvablyFairService());
        }

        void setTopCards(String... codes) {
            List<Card> top = Arrays.stream(codes).map(Card::fromCode).toList();
            this.nextDeck = buildOrderedDeck(top);
        }

        @Override
        public List<Card> shuffleDeck(String serverSeed, String clientSeed, long nonce) {
            return nextDeck;
        }

        private static List<Card> buildOrderedDeck(List<Card> topCards) {
            Set<Card> deck = new LinkedHashSet<>(topCards);
            for (Suit suit : Suit.values()) {
                for (Rank rank : Rank.values()) {
                    deck.add(new Card(rank, suit));
                }
            }
            return List.copyOf(deck);
        }
    }

    private static class RecordingDomainEventPublisher extends DomainEventPublisher {
        private final List<GameResolvedPayload> recordedPayloads = new ArrayList<>();

        RecordingDomainEventPublisher() {
            super(null, null, null);
        }

        @Override
        public OutboxEvent recordGameResolved(GameResolvedPayload payload) {
            recordedPayloads.add(payload);
            return new OutboxEvent();
        }
    }
}

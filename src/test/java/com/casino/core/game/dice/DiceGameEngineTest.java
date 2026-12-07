package com.casino.core.game.dice;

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
import com.casino.core.game.dice.dto.DiceBetHistoryItem;
import com.casino.core.game.dice.dto.DiceBetRequest;
import com.casino.core.game.dice.dto.DiceBetResponse;
import com.casino.core.repository.AccountRepository;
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
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiceGameEngineTest {

    private static final String TEST_SERVER_SEED = "a".repeat(64);
    private static final String TEST_SERVER_SEED_HASH = "b".repeat(64);
    private static final String TEST_CLIENT_SEED = "player-seed-2026";

    private UUID accountId;
    private UUID seedId;
    private Account accountRef;
    private GameSeed seedRef;

    private List<String> executionOrder;
    private List<DiceBet> savedBets;
    private List<DiceBet> storedHistory;
    private int saveAndFlushCalls;

    private RecordingSettlementService settlementService;
    private RecordingSeedService seedService;
    private StubProvablyFairService provablyFairService;
    private RecordingDomainEventPublisher domainEventPublisher;
    private DiceGameEngine diceGameEngine;

    @BeforeEach
    void setUp() throws Exception {
        accountId = UUID.randomUUID();
        seedId = UUID.randomUUID();

        accountRef = new Account();
        setField(accountRef, "id", accountId);

        seedRef = new GameSeed();
        seedRef.setId(seedId);

        executionOrder = new ArrayList<>();
        savedBets = new ArrayList<>();
        storedHistory = new ArrayList<>();
        saveAndFlushCalls = 0;

        settlementService = new RecordingSettlementService(executionOrder);
        seedService = new RecordingSeedService(executionOrder, seedId);
        provablyFairService = new StubProvablyFairService();
        domainEventPublisher = new RecordingDomainEventPublisher();

        AccountRepository accountRepository = (AccountRepository) Proxy.newProxyInstance(
                AccountRepository.class.getClassLoader(),
                new Class<?>[]{AccountRepository.class},
                (proxy, method, args) -> {
                    if ("getReferenceById".equals(method.getName()) && accountId.equals(args[0])) {
                        return accountRef;
                    }
                    throw new UnsupportedOperationException("Unexpected AccountRepository call: " + method.getName());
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

        DiceBetRepository diceBetRepository = (DiceBetRepository) Proxy.newProxyInstance(
                DiceBetRepository.class.getClassLoader(),
                new Class<?>[]{DiceBetRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "saveAndFlush" -> {
                        executionOrder.add("SAVE_AND_FLUSH_BET");
                        saveAndFlushCalls++;
                        DiceBet bet = (DiceBet) args[0];
                        if (bet.getCreatedAt() == null) {
                            bet.setCreatedAt(Instant.now());
                        }
                        savedBets.add(bet);
                        yield bet;
                    }
                    case "findByAccountIdOrderByCreatedAtDesc" -> {
                        UUID queryAccountId = (UUID) args[0];
                        Pageable pageable = (Pageable) args[1];
                        List<DiceBet> filtered = storedHistory.stream()
                                .filter(b -> b.getAccount() != null && queryAccountId.equals(b.getAccount().getId()))
                                .toList();
                        int start = (int) Math.min(pageable.getOffset(), filtered.size());
                        int end = Math.min(start + pageable.getPageSize(), filtered.size());
                        yield new PageImpl<>(filtered.subList(start, end), pageable, filtered.size());
                    }
                    default -> throw new UnsupportedOperationException("Unexpected DiceBetRepository call: " + method.getName());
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

        diceGameEngine = new DiceGameEngine(
                settlementService,
                seedService,
                provablyFairService,
                diceBetRepository,
                accountRepository,
                gameSeedRepository,
                domainEventPublisher,
                metricsRegistry
        );
    }

    @Test
    void getGameTypeReturnsDice() {
        assertEquals(GameType.DICE, diceGameEngine.getGameType());
    }

    @Test
    void playUnderWinComputesExactMathCreditsWinAndSharesRoundId() {
        settlementService.balanceAfterDebit = new BigDecimal("950.0000");
        settlementService.balanceAfterCredit = new BigDecimal("1049.0000");
        provablyFairService.nextRoll = new BigDecimal("49.99");

        DiceBetRequest request = new DiceBetRequest(
                new BigDecimal("50"),
                new BigDecimal("50.0"),
                DiceCondition.UNDER
        );

        DiceBetResponse response = diceGameEngine.play(accountId, request, "  idem-under-win  ");

        assertTrue(response.won());
        assertEquals(new BigDecimal("50.0000"), response.betAmount());
        assertEquals(new BigDecimal("50.00"), response.target());
        assertEquals(DiceCondition.UNDER, response.condition());
        assertEquals(new BigDecimal("50.00"), response.winChance());
        assertEquals(new BigDecimal("1.9800"), response.multiplier());
        assertEquals(new BigDecimal("49.99"), response.rollResult());
        assertEquals(new BigDecimal("99.0000"), response.payout());
        assertEquals(new BigDecimal("1049.0000"), response.newBalance());
        assertEquals(TEST_SERVER_SEED_HASH, response.serverSeedHash());
        assertEquals(TEST_CLIENT_SEED, response.clientSeed());
        assertEquals(0L, response.nonce());
        assertNotNull(response.betId());
        assertNotNull(response.createdAt());

        assertEquals(List.of("DEBIT_BET", "CONSUME_NONCE", "CREDIT_WIN", "SAVE_AND_FLUSH_BET"), executionOrder);
        assertEquals(1, saveAndFlushCalls);
        assertEquals(response.betId(), settlementService.lastDebitRoundId);
        assertEquals(response.betId(), settlementService.lastCreditRoundId);
        assertEquals(GameType.DICE, settlementService.lastDebitGameType);
        assertEquals(GameType.DICE, settlementService.lastCreditGameType);
        assertEquals("idem-under-win", settlementService.lastDebitIdempotencyKey);
        assertEquals("idem-under-win", settlementService.lastCreditIdempotencyKey);

        assertEquals(1, savedBets.size());
        DiceBet persisted = savedBets.get(0);
        assertEquals(response.betId(), persisted.getId());
        assertEquals(accountRef, persisted.getAccount());
        assertEquals(seedRef, persisted.getSeed());
        assertEquals("idem-under-win", persisted.getIdempotencyKey());
        assertNotNull(persisted.getCreatedAt());
        assertTrue(persisted.isNew());
    }

    @Test
    void playUnderExactBoundaryAndLossDoNotCreditWin() {
        settlementService.balanceAfterDebit = new BigDecimal("900.0000");
        provablyFairService.nextRoll = new BigDecimal("50.00");

        DiceBetRequest request = new DiceBetRequest(
                new BigDecimal("100.00"),
                new BigDecimal("50.00"),
                DiceCondition.UNDER
        );

        DiceBetResponse boundaryResponse = diceGameEngine.play(accountId, request, "idem-under-boundary");

        assertFalse(boundaryResponse.won(), "roll == target must lose for UNDER");
        assertEquals(new BigDecimal("0.0000"), boundaryResponse.payout());
        assertEquals(new BigDecimal("900.0000"), boundaryResponse.newBalance());
        assertEquals(List.of("DEBIT_BET", "CONSUME_NONCE", "SAVE_AND_FLUSH_BET"), executionOrder);
        assertNotNull(boundaryResponse.createdAt());
        assertEquals(0, settlementService.creditCalls);

        executionOrder.clear();
        provablyFairService.nextRoll = new BigDecimal("75.25");
        DiceBetResponse lossResponse = diceGameEngine.play(accountId, request, "idem-under-loss");

        assertFalse(lossResponse.won());
        assertEquals(new BigDecimal("0.0000"), lossResponse.payout());
        assertEquals(0, settlementService.creditCalls);
        assertEquals(1L, lossResponse.nonce());
    }

    @Test
    void playOverWinAndExactBoundaryLossVerifyWinChanceAndMultiplier() {
        settlementService.balanceAfterDebit = new BigDecimal("975.0000");
        settlementService.balanceAfterCredit = new BigDecimal("1074.0200");
        provablyFairService.nextRoll = new BigDecimal("50.01");

        DiceBetRequest request = new DiceBetRequest(
                new BigDecimal("25.00"),
                new BigDecimal("50.00"),
                DiceCondition.OVER
        );

        DiceBetResponse winResponse = diceGameEngine.play(accountId, request, "idem-over-win");

        BigDecimal expectedWinChance = new BigDecimal("49.99");
        BigDecimal expectedMultiplier = new BigDecimal("1.9804"); // 99.00 / 49.99 = 1.980396079... -> 1.9804
        BigDecimal expectedPayout = new BigDecimal("49.5100"); // 25.0000 * 1.9804

        assertTrue(winResponse.won());
        assertEquals(expectedWinChance, winResponse.winChance());
        assertEquals(expectedMultiplier, winResponse.multiplier());
        assertEquals(expectedPayout, winResponse.payout());
        assertEquals(List.of("DEBIT_BET", "CONSUME_NONCE", "CREDIT_WIN", "SAVE_AND_FLUSH_BET"), executionOrder);
        assertNotNull(winResponse.createdAt());
        assertEquals(1, settlementService.creditCalls);

        executionOrder.clear();
        provablyFairService.nextRoll = new BigDecimal("50.00");
        DiceBetResponse boundaryLoss = diceGameEngine.play(accountId, request, "idem-over-boundary");

        assertFalse(boundaryLoss.won(), "roll == target must lose for OVER");
        assertEquals(expectedWinChance, boundaryLoss.winChance());
        assertEquals(expectedMultiplier, boundaryLoss.multiplier());
        assertEquals(new BigDecimal("0.0000"), boundaryLoss.payout());
        assertEquals(new BigDecimal("975.0000"), boundaryLoss.newBalance());
        assertEquals(List.of("DEBIT_BET", "CONSUME_NONCE", "SAVE_AND_FLUSH_BET"), executionOrder);
        assertNotNull(boundaryLoss.createdAt());
        assertEquals(1, settlementService.creditCalls);
    }

    @Test
    void insufficientFundsAbortsBeforeConsumingNonceOrSavingBet() {
        settlementService.throwInsufficientFundsOnDebit = true;

        DiceBetRequest request = new DiceBetRequest(
                new BigDecimal("500.00"),
                new BigDecimal("50.00"),
                DiceCondition.UNDER
        );

        assertThrows(InsufficientFundsException.class,
                () -> diceGameEngine.play(accountId, request, "idem-insufficient"));

        assertEquals(List.of("DEBIT_BET"), executionOrder);
        assertEquals(0, seedService.consumeCalls);
        assertEquals(0, settlementService.creditCalls);
        assertTrue(savedBets.isEmpty());
    }

    @Test
    void blankIdempotencyKeyNormalizesToNullAcrossSettlementAndAuditEntity() {
        settlementService.balanceAfterDebit = new BigDecimal("990.0000");
        provablyFairService.nextRoll = new BigDecimal("90.00");

        DiceBetRequest request = new DiceBetRequest(
                new BigDecimal("10.00"),
                new BigDecimal("50.00"),
                DiceCondition.UNDER
        );

        diceGameEngine.play(accountId, request, "   ");

        assertNull(settlementService.lastDebitIdempotencyKey);
        assertNull(savedBets.get(0).getIdempotencyKey());
    }

    @Test
    void validatesPlayInputsBeforeAcquiringAnyLocks() {
        DiceBetRequest validRequest = new DiceBetRequest(
                new BigDecimal("10.00"),
                new BigDecimal("50.00"),
                DiceCondition.UNDER
        );

        assertThrows(IllegalArgumentException.class,
                () -> diceGameEngine.play(null, validRequest, "k"));
        assertThrows(IllegalArgumentException.class,
                () -> diceGameEngine.play(accountId, null, "k"));
        assertThrows(IllegalArgumentException.class,
                () -> diceGameEngine.play(accountId, new DiceBetRequest(null, new BigDecimal("50.00"), DiceCondition.UNDER), "k"));
        assertThrows(IllegalArgumentException.class,
                () -> diceGameEngine.play(accountId, new DiceBetRequest(BigDecimal.ZERO, new BigDecimal("50.00"), DiceCondition.UNDER), "k"));
        assertThrows(IllegalArgumentException.class,
                () -> diceGameEngine.play(accountId, new DiceBetRequest(new BigDecimal("-5.00"), new BigDecimal("50.00"), DiceCondition.UNDER), "k"));
        assertThrows(IllegalArgumentException.class,
                () -> diceGameEngine.play(accountId, new DiceBetRequest(new BigDecimal("0.00001"), new BigDecimal("50.00"), DiceCondition.UNDER), "k"));
        assertThrows(IllegalArgumentException.class,
                () -> diceGameEngine.play(accountId, new DiceBetRequest(new BigDecimal("10.00"), null, DiceCondition.UNDER), "k"));
        assertThrows(IllegalArgumentException.class,
                () -> diceGameEngine.play(accountId, new DiceBetRequest(new BigDecimal("10.00"), new BigDecimal("0.99"), DiceCondition.UNDER), "k"));
        assertThrows(IllegalArgumentException.class,
                () -> diceGameEngine.play(accountId, new DiceBetRequest(new BigDecimal("10.00"), new BigDecimal("98.01"), DiceCondition.OVER), "k"));
        assertThrows(IllegalArgumentException.class,
                () -> diceGameEngine.play(accountId, new DiceBetRequest(new BigDecimal("10.00"), new BigDecimal("50.123"), DiceCondition.UNDER), "k"));
        assertThrows(IllegalArgumentException.class,
                () -> diceGameEngine.play(accountId, new DiceBetRequest(new BigDecimal("10.00"), new BigDecimal("50.00"), null), "k"));

        assertTrue(executionOrder.isEmpty());
        assertEquals(0, settlementService.debitCalls);
        assertEquals(0, seedService.consumeCalls);
        assertEquals(0, saveAndFlushCalls);
        assertTrue(savedBets.isEmpty());
    }

    @Test
    void rejectsBetAmountWithMoreThanFourNonZeroDecimals() {
        for (String invalidAmount : List.of("10.12345", "1.99999", "0.00001")) {
            DiceBetRequest request = new DiceBetRequest(
                    new BigDecimal(invalidAmount),
                    new BigDecimal("50.00"),
                    DiceCondition.UNDER
            );
            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> diceGameEngine.play(accountId, request, "idem-precision-" + invalidAmount));
            assertEquals("betAmount must have at most 4 decimal places", ex.getMessage());
        }

        assertTrue(executionOrder.isEmpty());
        assertEquals(0, settlementService.debitCalls);
        assertEquals(0, seedService.consumeCalls);
        assertEquals(0, saveAndFlushCalls);
        assertTrue(savedBets.isEmpty());
    }

    @Test
    void acceptsBetAmountWithTrailingZerosBeyondFourDecimals() {
        settlementService.balanceAfterDebit = new BigDecimal("989.5000");
        provablyFairService.nextRoll = new BigDecimal("75.00");

        DiceBetRequest request = new DiceBetRequest(
                new BigDecimal("10.50000"),
                new BigDecimal("50.00"),
                DiceCondition.UNDER
        );

        DiceBetResponse response = diceGameEngine.play(accountId, request, "idem-trailing-zeros");

        assertEquals(new BigDecimal("10.5000"), response.betAmount());
        assertNotNull(response.createdAt());
        assertEquals(1, saveAndFlushCalls);
        assertEquals(new BigDecimal("10.5000"), savedBets.get(0).getBetAmount());
    }

    @Test
    void rejectsIdempotencyKeyExceeding128CharactersAndAccepts128Characters() {
        DiceBetRequest request = new DiceBetRequest(
                new BigDecimal("10.00"),
                new BigDecimal("50.00"),
                DiceCondition.UNDER
        );

        String overLimitKey = "k".repeat(129);
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> diceGameEngine.play(accountId, request, overLimitKey));
        assertEquals("idempotencyKey must be at most 128 characters", ex.getMessage());
        assertTrue(executionOrder.isEmpty());
        assertEquals(0, settlementService.debitCalls);
        assertEquals(0, seedService.consumeCalls);
        assertEquals(0, saveAndFlushCalls);

        settlementService.balanceAfterDebit = new BigDecimal("990.0000");
        provablyFairService.nextRoll = new BigDecimal("75.00");
        String maxKey = "k".repeat(128);
        DiceBetResponse response = diceGameEngine.play(accountId, request, "  " + maxKey + "  ");

        assertNotNull(response.createdAt());
        assertEquals(1, saveAndFlushCalls);
        assertEquals(maxKey, settlementService.lastDebitIdempotencyKey);
        assertEquals(maxKey, savedBets.get(0).getIdempotencyKey());
    }

    @Test
    void getHistoryMapsPagedDiceBetHistoryItemsCleanly() {
        DiceBet bet1 = new DiceBet();
        bet1.setId(UUID.randomUUID());
        bet1.setAccount(accountRef);
        bet1.setSeed(seedRef);
        bet1.setBetAmount(new BigDecimal("20.0000"));
        bet1.setTarget(new BigDecimal("45.00"));
        bet1.setCondition(DiceCondition.UNDER);
        bet1.setWinChance(new BigDecimal("45.00"));
        bet1.setMultiplier(new BigDecimal("2.2000"));
        bet1.setRollResult(new BigDecimal("12.34"));
        bet1.setPayout(new BigDecimal("44.0000"));
        bet1.setWon(true);
        bet1.setServerSeedHash(TEST_SERVER_SEED_HASH);
        bet1.setClientSeed(TEST_CLIENT_SEED);
        bet1.setNonce(5L);
        bet1.setCreatedAt(Instant.parse("2026-12-06T16:10:00Z"));
        bet1.markNotNew();

        DiceBet bet2 = new DiceBet();
        bet2.setId(UUID.randomUUID());
        bet2.setAccount(accountRef);
        bet2.setSeed(seedRef);
        bet2.setBetAmount(new BigDecimal("10.0000"));
        bet2.setTarget(new BigDecimal("80.00"));
        bet2.setCondition(DiceCondition.OVER);
        bet2.setWinChance(new BigDecimal("19.99"));
        bet2.setMultiplier(new BigDecimal("4.9525"));
        bet2.setRollResult(new BigDecimal("42.00"));
        bet2.setPayout(new BigDecimal("0.0000"));
        bet2.setWon(false);
        bet2.setServerSeedHash(TEST_SERVER_SEED_HASH);
        bet2.setClientSeed(TEST_CLIENT_SEED);
        bet2.setNonce(4L);
        bet2.setCreatedAt(Instant.parse("2026-12-06T16:09:00Z"));
        bet2.markNotNew();

        storedHistory.add(bet1);
        storedHistory.add(bet2);

        Page<DiceBetHistoryItem> page = diceGameEngine.getHistory(accountId, PageRequest.of(0, 1));

        assertEquals(2, page.getTotalElements());
        assertEquals(2, page.getTotalPages());
        assertEquals(1, page.getContent().size());

        DiceBetHistoryItem item = page.getContent().get(0);
        assertEquals(bet1.getId(), item.betId());
        assertEquals(new BigDecimal("20.0000"), item.betAmount());
        assertEquals(new BigDecimal("45.00"), item.target());
        assertEquals(DiceCondition.UNDER, item.condition());
        assertEquals(new BigDecimal("45.00"), item.winChance());
        assertEquals(new BigDecimal("2.2000"), item.multiplier());
        assertEquals(new BigDecimal("12.34"), item.rollResult());
        assertTrue(item.won());
        assertEquals(new BigDecimal("44.0000"), item.payout());
        assertEquals(TEST_SERVER_SEED_HASH, item.serverSeedHash());
        assertEquals(TEST_CLIENT_SEED, item.clientSeed());
        assertEquals(5L, item.nonce());
        assertEquals(bet1.getCreatedAt(), item.createdAt());

        assertFalse(bet1.isNew());
        assertThrows(IllegalArgumentException.class, () -> diceGameEngine.getHistory(null, PageRequest.of(0, 10)));
        assertThrows(IllegalArgumentException.class, () -> diceGameEngine.getHistory(accountId, null));
    }

    @Test
    void playEmitsGameResolvedPayloadOnWinAndLoss() {
        settlementService.balanceAfterDebit = new BigDecimal("900.0000");
        settlementService.balanceAfterCredit = new BigDecimal("1098.0000");
        provablyFairService.nextRoll = new BigDecimal("25.00");

        DiceBetResponse winResponse = diceGameEngine.play(
                accountId,
                new DiceBetRequest(new BigDecimal("100.0000"), new BigDecimal("50.00"), DiceCondition.UNDER),
                "dice-emit-win"
        );

        assertEquals(1, domainEventPublisher.recordedPayloads.size());
        GameResolvedPayload winPayload = domainEventPublisher.recordedPayloads.get(0);
        assertEquals(winResponse.betId(), winPayload.roundId());
        assertEquals(accountId, winPayload.accountId());
        assertEquals(GameType.DICE, winPayload.gameType());
        assertEquals(new BigDecimal("100.0000"), winPayload.betAmount());
        assertEquals(new BigDecimal("198.0000"), winPayload.payout());
        assertEquals(new BigDecimal("98.0000"), winPayload.netProfit());
        assertTrue(winPayload.won());
        assertEquals("WIN", winPayload.outcome());
        assertNotNull(winPayload.settledAt());

        provablyFairService.nextRoll = new BigDecimal("75.00");
        DiceBetResponse lossResponse = diceGameEngine.play(
                accountId,
                new DiceBetRequest(new BigDecimal("50.0000"), new BigDecimal("50.00"), DiceCondition.UNDER),
                "dice-emit-loss"
        );

        assertEquals(2, domainEventPublisher.recordedPayloads.size());
        GameResolvedPayload lossPayload = domainEventPublisher.recordedPayloads.get(1);
        assertEquals(lossResponse.betId(), lossPayload.roundId());
        assertEquals(new BigDecimal("50.0000"), lossPayload.betAmount());
        assertEquals(new BigDecimal("0.0000"), lossPayload.payout());
        assertEquals(new BigDecimal("-50.0000"), lossPayload.netProfit());
        assertFalse(lossPayload.won());
        assertEquals("LOSS", lossPayload.outcome());
    }

    @Test
    void playDoesNotEmitGameResolvedPayloadOnInsufficientFunds() {
        settlementService.throwInsufficientFundsOnDebit = true;

        assertThrows(
                InsufficientFundsException.class,
                () -> diceGameEngine.play(
                        accountId,
                        new DiceBetRequest(new BigDecimal("100.0000"), new BigDecimal("50.00"), DiceCondition.UNDER),
                        "dice-emit-fail"
                )
        );
        assertTrue(domainEventPublisher.recordedPayloads.isEmpty());
    }

    private static void setField(Object target, String fieldName, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static class RecordingSettlementService extends GameSettlementService {
        private final List<String> executionOrder;
        private boolean throwInsufficientFundsOnDebit;
        private BigDecimal balanceAfterDebit = BigDecimal.ZERO;
        private BigDecimal balanceAfterCredit = BigDecimal.ZERO;

        private int debitCalls;
        private int creditCalls;
        private UUID lastDebitRoundId;
        private UUID lastCreditRoundId;
        private GameType lastDebitGameType;
        private GameType lastCreditGameType;
        private String lastDebitIdempotencyKey;
        private String lastCreditIdempotencyKey;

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
            lastDebitRoundId = roundId;
            lastDebitGameType = gameType;
            lastDebitIdempotencyKey = idempotencyKey;
            if (throwInsufficientFundsOnDebit) {
                throw new InsufficientFundsException("Insufficient funds");
            }
            return balanceAfterDebit;
        }

        @Override
        public BigDecimal creditWin(UUID accountId,
                                    BigDecimal payout,
                                    GameType gameType,
                                    UUID roundId,
                                    String baseIdempotencyKey) {
            executionOrder.add("CREDIT_WIN");
            creditCalls++;
            lastCreditRoundId = roundId;
            lastCreditGameType = gameType;
            lastCreditIdempotencyKey = baseIdempotencyKey;
            return balanceAfterCredit;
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

    private static class StubProvablyFairService extends ProvablyFairService {
        private BigDecimal nextRoll = new BigDecimal("50.00");

        @Override
        public BigDecimal deriveDiceRoll(String serverSeed, String clientSeed, long nonce) {
            return nextRoll;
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

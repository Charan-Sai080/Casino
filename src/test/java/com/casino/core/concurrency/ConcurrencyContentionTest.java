package com.casino.core.concurrency;

import com.casino.core.domain.Account;
import com.casino.core.domain.WalletTransaction;
import com.casino.core.event.DomainEventPublisher;
import com.casino.core.event.OutboxEvent;
import com.casino.core.event.OutboxEventRepository;
import com.casino.core.event.worker.DeadLetterEventRepository;
import com.casino.core.exception.InsufficientFundsException;
import com.casino.core.fairness.GameSeed;
import com.casino.core.fairness.GameSeedRepository;
import com.casino.core.fairness.ProvablyFairService;
import com.casino.core.fairness.SeedService;
import com.casino.core.fairness.SeedStatus;
import com.casino.core.game.GameSettlementService;
import com.casino.core.game.blackjack.BlackjackAction;
import com.casino.core.game.blackjack.BlackjackGameEngine;
import com.casino.core.game.blackjack.BlackjackRound;
import com.casino.core.game.blackjack.BlackjackRoundRepository;
import com.casino.core.game.blackjack.BlackjackState;
import com.casino.core.game.blackjack.dto.BlackjackActionRequest;
import com.casino.core.game.blackjack.dto.BlackjackRoundView;
import com.casino.core.game.blackjack.dto.StartBlackjackRequest;
import com.casino.core.game.card.Card;
import com.casino.core.game.card.ProvablyFairDeckService;
import com.casino.core.game.card.Rank;
import com.casino.core.game.card.Suit;
import com.casino.core.game.dice.DiceBet;
import com.casino.core.game.dice.DiceBetRepository;
import com.casino.core.game.dice.DiceCondition;
import com.casino.core.game.dice.DiceGameEngine;
import com.casino.core.game.dice.dto.DiceBetRequest;
import com.casino.core.game.dice.dto.DiceBetResponse;
import com.casino.core.observability.CasinoMetricsRegistry;
import com.casino.core.repository.AccountRepository;
import com.casino.core.repository.WalletTransactionRepository;
import com.casino.core.service.WalletService;
import com.casino.core.ws.WebSocketPresenceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure JUnit 5 multithreaded contention suite verifying pessimistic row-lock serialization,
 * transaction rollback semantics on exception, nonce uniqueness, and state-machine exclusivity.
 */
class ConcurrencyContentionTest {

    private static final String TEST_SERVER_SEED = "a".repeat(64);
    private static final String TEST_SERVER_SEED_HASH = "b".repeat(64);
    private static final String TEST_CLIENT_SEED = "contention-client-seed";

    private TransactionalInMemoryStore store;
    private WalletService walletService;
    private GameSettlementService gameSettlementService;
    private SeedService seedService;
    private DiceGameEngine diceGameEngine;
    private BlackjackGameEngine blackjackGameEngine;

    private UUID accountId;
    private UUID seedId;

    @BeforeEach
    void setUp() throws Exception {
        store = new TransactionalInMemoryStore();
        accountId = UUID.randomUUID();
        seedId = UUID.randomUUID();

        Account account = new Account();
        setField(account, "id", accountId);
        store.accounts.put(accountId, account);

        GameSeed activeSeed = new GameSeed();
        activeSeed.setId(seedId);
        activeSeed.setAccount(account);
        activeSeed.setServerSeed(TEST_SERVER_SEED);
        activeSeed.setServerSeedHash(TEST_SERVER_SEED_HASH);
        activeSeed.setClientSeed(TEST_CLIENT_SEED);
        activeSeed.setNonce(0L);
        activeSeed.setStatus(SeedStatus.ACTIVE);
        store.seedsByAccount.put(accountId, activeSeed);

        AccountRepository accountRepository = createAccountRepositoryProxy();
        WalletTransactionRepository walletTransactionRepository = createWalletTransactionRepositoryProxy();
        GameSeedRepository gameSeedRepository = createGameSeedRepositoryProxy();
        DiceBetRepository diceBetRepository = createDiceBetRepositoryProxy();
        BlackjackRoundRepository blackjackRoundRepository = createBlackjackRoundRepositoryProxy();
        OutboxEventRepository outboxEventRepository = createOutboxRepositoryProxy();
        DeadLetterEventRepository dlqRepository = createDlqRepositoryProxy();

        ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        DomainEventPublisher domainEventPublisher = new DomainEventPublisher(
                outboxEventRepository,
                objectMapper,
                event -> { }
        );
        CasinoMetricsRegistry metricsRegistry = new CasinoMetricsRegistry(
                new WebSocketPresenceService(),
                outboxEventRepository,
                dlqRepository
        );

        walletService = new WalletService(accountRepository, walletTransactionRepository);
        gameSettlementService = new GameSettlementService(walletService);

        // Deterministic losing roll for Dice contention test so wins do not replenish balance
        ProvablyFairService deterministicLosingDiceFairness = new ProvablyFairService() {
            @Override
            public BigDecimal deriveDiceRoll(String serverSeed, String clientSeed, long nonce) {
                return new BigDecimal("99.99");
            }
        };

        seedService = new SeedService(gameSeedRepository, accountRepository, deterministicLosingDiceFairness);
        diceGameEngine = new DiceGameEngine(
                gameSettlementService,
                seedService,
                deterministicLosingDiceFairness,
                diceBetRepository,
                accountRepository,
                gameSeedRepository,
                domainEventPublisher,
                metricsRegistry
        );

        // Deterministic non-blackjack deck: player gets 5S + 6H (11), dealer gets 7C + 8D (15),
        // subsequent draws (10S, 9H, ...) keep round in PLAYER_TURN on startRound and settle cleanly on STAND.
        ProvablyFairDeckService deterministicDeckService = new ProvablyFairDeckService(deterministicLosingDiceFairness) {
            @Override
            public List<Card> shuffleDeck(String serverSeed, String clientSeed, long nonce) {
                List<Card> deck = new ArrayList<>(52);
                deck.add(new Card(Rank.FIVE, Suit.SPADES));   // player card 1
                deck.add(new Card(Rank.SEVEN, Suit.CLUBS));   // dealer card 1
                deck.add(new Card(Rank.SIX, Suit.HEARTS));    // player card 2 -> 11 (PLAYER_TURN)
                deck.add(new Card(Rank.EIGHT, Suit.DIAMONDS)); // dealer card 2 -> 15
                deck.add(new Card(Rank.TEN, Suit.SPADES));    // dealer draw -> 25 (bust)
                for (Suit suit : Suit.values()) {
                    for (Rank rank : Rank.values()) {
                        Card card = new Card(rank, suit);
                        if (!deck.contains(card)) {
                            deck.add(card);
                        }
                    }
                }
                return deck;
            }
        };

        blackjackGameEngine = new BlackjackGameEngine(
                gameSettlementService,
                seedService,
                deterministicDeckService,
                blackjackRoundRepository,
                accountRepository,
                gameSeedRepository,
                walletTransactionRepository,
                domainEventPublisher,
                metricsRegistry
        );
    }

    @Test
    void walletServiceDoubleSpendContentionAllowsOnlyTwoBetsOutOfTwenty() throws Exception {
        seedInitialBalance(new BigDecimal("250.00"));

        int threads = 20;
        AtomicInteger successes = new AtomicInteger();
        AtomicInteger insufficientFunds = new AtomicInteger();
        List<Throwable> unexpectedErrors = Collections.synchronizedList(new ArrayList<>());

        runConcurrently(threads, i -> {
            try {
                store.runInTransaction(() -> walletService.processTransaction(
                        accountId,
                        new BigDecimal("100.00"),
                        "BET",
                        "wallet-bet-" + i
                ));
                successes.incrementAndGet();
            } catch (InsufficientFundsException ex) {
                insufficientFunds.incrementAndGet();
            } catch (Throwable t) {
                unexpectedErrors.add(t);
            }
            return null;
        });

        assertTrue(unexpectedErrors.isEmpty(), "Unexpected errors: " + unexpectedErrors);
        assertEquals(2, successes.get(), "Exactly 2 bets of 100.00 should succeed from 250.00");
        assertEquals(18, insufficientFunds.get(), "Exactly 18 bets should fail with InsufficientFundsException");
        assertEquals(new BigDecimal("50.0000"), walletService.getBalance(accountId));
    }

    @Test
    void diceGameEngineConcurrentNonceAndLedgerContentionProducesDistinctNonces() throws Exception {
        seedInitialBalance(new BigDecimal("250.00"));

        int threads = 16;
        AtomicInteger successes = new AtomicInteger();
        AtomicInteger insufficientFunds = new AtomicInteger();
        List<Throwable> unexpectedErrors = Collections.synchronizedList(new ArrayList<>());

        runConcurrently(threads, i -> {
            try {
                DiceBetRequest request = new DiceBetRequest(
                        new BigDecimal("50.00"),
                        new BigDecimal("50.00"),
                        DiceCondition.UNDER
                );
                store.runInTransaction(() -> diceGameEngine.play(accountId, request, "dice-idem-" + i));
                successes.incrementAndGet();
            } catch (InsufficientFundsException ex) {
                insufficientFunds.incrementAndGet();
            } catch (Throwable t) {
                unexpectedErrors.add(t);
            }
            return null;
        });

        assertTrue(unexpectedErrors.isEmpty(), "Unexpected errors: " + unexpectedErrors);
        assertEquals(5, successes.get(), "Exactly 5 bets of 50.00 should succeed from 250.00");
        assertEquals(11, insufficientFunds.get(), "Exactly 11 bets should fail with InsufficientFundsException");
        assertEquals(new BigDecimal("0.0000"), walletService.getBalance(accountId));

        assertEquals(5, store.diceBets.size());
        Set<Long> nonces = new HashSet<>();
        Set<String> seedNoncePairs = new HashSet<>();
        for (DiceBet bet : store.diceBets) {
            nonces.add(bet.getNonce());
            assertTrue(
                    seedNoncePairs.add(bet.getSeed().getId() + ":" + bet.getNonce()),
                    "Duplicate (seed_id, nonce) collision detected"
            );
        }
        assertEquals(Set.of(0L, 1L, 2L, 3L, 4L), nonces);
        assertEquals(5L, store.seedsByAccount.get(accountId).getNonce());
    }

    @Test
    void blackjackConcurrentStartRoundAndStandActionEnforceSingleWinner() throws Exception {
        seedInitialBalance(new BigDecimal("1000.00"));

        // Phase 1: 8 concurrent startRound calls for the same account
        int startThreads = 8;
        AtomicInteger startSuccesses = new AtomicInteger();
        AtomicInteger startIllegalStates = new AtomicInteger();
        List<BlackjackRoundView> startedRounds = Collections.synchronizedList(new ArrayList<>());
        List<Throwable> startUnexpected = Collections.synchronizedList(new ArrayList<>());

        runConcurrently(startThreads, i -> {
            try {
                BlackjackRoundView view = store.runInTransaction(() -> blackjackGameEngine.startRound(
                        accountId,
                        new StartBlackjackRequest(new BigDecimal("100.00")),
                        "bj-start-" + i
                ));
                startedRounds.add(view);
                startSuccesses.incrementAndGet();
            } catch (IllegalStateException ex) {
                startIllegalStates.incrementAndGet();
            } catch (Throwable t) {
                startUnexpected.add(t);
            }
            return null;
        });

        assertTrue(startUnexpected.isEmpty(), "Unexpected start errors: " + startUnexpected);
        assertEquals(1, startSuccesses.get(), "Exactly 1 startRound should succeed");
        assertEquals(7, startIllegalStates.get(), "Exactly 7 startRound calls should fail with IllegalStateException");
        assertEquals(1, startedRounds.size());

        BlackjackRoundView activeRound = startedRounds.get(0);
        assertEquals(BlackjackState.PLAYER_TURN, activeRound.state());
        UUID roundId = activeRound.roundId();
        assertNotNull(roundId);
        // Only the 1 successful startRound should have debited 100.00 (7 failed ones rolled back)
        assertEquals(new BigDecimal("900.0000"), walletService.getBalance(accountId));

        // Phase 2: 8 concurrent STAND actions on that active roundId with distinct idempotency keys
        int actionThreads = 8;
        AtomicInteger actionSuccesses = new AtomicInteger();
        AtomicInteger actionIllegalStates = new AtomicInteger();
        List<BlackjackRoundView> completedViews = Collections.synchronizedList(new ArrayList<>());
        List<Throwable> actionUnexpected = Collections.synchronizedList(new ArrayList<>());

        runConcurrently(actionThreads, i -> {
            try {
                BlackjackRoundView view = store.runInTransaction(() -> blackjackGameEngine.performAction(
                        accountId,
                        roundId,
                        new BlackjackActionRequest(BlackjackAction.STAND),
                        "bj-stand-" + i
                ));
                completedViews.add(view);
                actionSuccesses.incrementAndGet();
            } catch (IllegalStateException ex) {
                actionIllegalStates.incrementAndGet();
            } catch (Throwable t) {
                actionUnexpected.add(t);
            }
            return null;
        });

        assertTrue(actionUnexpected.isEmpty(), "Unexpected action errors: " + actionUnexpected);
        assertEquals(1, actionSuccesses.get(), "Exactly 1 STAND action should succeed");
        assertEquals(7, actionIllegalStates.get(), "Exactly 7 STAND actions should fail with IllegalStateException");
        assertEquals(1, completedViews.size());
        assertEquals(BlackjackState.COMPLETED, completedViews.get(0).state());
        assertEquals(1, store.roundsById.get(roundId).getActionCount());
        // Settled once: initial 1000 - 100 bet + 200 win payout (dealer busted) = 1100.0000
        assertEquals(new BigDecimal("1100.0000"), walletService.getBalance(accountId));
    }

    private void seedInitialBalance(BigDecimal amount) throws Exception {
        store.runInTransaction(() -> walletService.processTransaction(
                accountId,
                amount,
                "DEPOSIT",
                "seed-deposit-" + UUID.randomUUID()
        ));
    }

    private void runConcurrently(int threadCount, IntFunctionWithException task) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch ready = new CountDownLatch(threadCount);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>(threadCount);

        for (int i = 0; i < threadCount; i++) {
            final int index = i;
            futures.add(executor.submit(() -> {
                ready.countDown();
                start.await();
                return task.apply(index);
            }));
        }

        assertTrue(ready.await(5, TimeUnit.SECONDS), "Worker threads did not become ready in time");
        start.countDown();

        try {
            for (Future<?> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @FunctionalInterface
    private interface IntFunctionWithException {
        Void apply(int index) throws Exception;
    }

    private AccountRepository createAccountRepositoryProxy() {
        return (AccountRepository) Proxy.newProxyInstance(
                AccountRepository.class.getClassLoader(),
                new Class<?>[]{AccountRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "findByIdForUpdate" -> {
                        UUID id = (UUID) args[0];
                        store.acquireAccountLock(id);
                        yield Optional.ofNullable(store.accounts.get(id));
                    }
                    case "getReferenceById" -> store.accounts.get((UUID) args[0]);
                    default -> throw new UnsupportedOperationException("Unexpected AccountRepository call: " + method.getName());
                }
        );
    }

    private WalletTransactionRepository createWalletTransactionRepositoryProxy() {
        return (WalletTransactionRepository) Proxy.newProxyInstance(
                WalletTransactionRepository.class.getClassLoader(),
                new Class<?>[]{WalletTransactionRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getBalanceForAccount" -> {
                        UUID id = (UUID) args[0];
                        BigDecimal sum = BigDecimal.ZERO.setScale(4, RoundingMode.HALF_EVEN);
                        for (WalletTransaction tx : store.walletTransactions) {
                            if (tx.getAccount() != null && id.equals(tx.getAccount().getId())) {
                                sum = sum.add(tx.getAmount());
                            }
                        }
                        yield sum.setScale(4, RoundingMode.HALF_EVEN);
                    }
                    case "save" -> {
                        WalletTransaction tx = (WalletTransaction) args[0];
                        store.addWalletTransaction(tx);
                        yield tx;
                    }
                    default -> throw new UnsupportedOperationException("Unexpected WalletTransactionRepository call: " + method.getName());
                }
        );
    }

    private GameSeedRepository createGameSeedRepositoryProxy() {
        return (GameSeedRepository) Proxy.newProxyInstance(
                GameSeedRepository.class.getClassLoader(),
                new Class<?>[]{GameSeedRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "findActiveByAccountIdForUpdate" -> {
                        UUID id = (UUID) args[0];
                        store.acquireSeedLock(id);
                        yield Optional.ofNullable(store.seedsByAccount.get(id))
                                .filter(s -> s.getStatus() == SeedStatus.ACTIVE);
                    }
                    case "save" -> {
                        GameSeed seed = (GameSeed) args[0];
                        store.saveSeed(seed);
                        yield seed;
                    }
                    case "getReferenceById" -> {
                        UUID id = (UUID) args[0];
                        yield store.seedsByAccount.values().stream()
                                .filter(s -> id.equals(s.getId()))
                                .findFirst()
                                .orElse(null);
                    }
                    default -> throw new UnsupportedOperationException("Unexpected GameSeedRepository call: " + method.getName());
                }
        );
    }

    private DiceBetRepository createDiceBetRepositoryProxy() {
        return (DiceBetRepository) Proxy.newProxyInstance(
                DiceBetRepository.class.getClassLoader(),
                new Class<?>[]{DiceBetRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "saveAndFlush" -> {
                        DiceBet bet = (DiceBet) args[0];
                        if (bet.getCreatedAt() == null) {
                            bet.setCreatedAt(Instant.now());
                        }
                        store.addDiceBet(bet);
                        yield bet;
                    }
                    default -> throw new UnsupportedOperationException("Unexpected DiceBetRepository call: " + method.getName());
                }
        );
    }

    private BlackjackRoundRepository createBlackjackRoundRepositoryProxy() {
        return (BlackjackRoundRepository) Proxy.newProxyInstance(
                BlackjackRoundRepository.class.getClassLoader(),
                new Class<?>[]{BlackjackRoundRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "existsByAccountIdAndState" -> {
                        UUID id = (UUID) args[0];
                        BlackjackState state = (BlackjackState) args[1];
                        yield store.roundsById.values().stream()
                                .anyMatch(r -> r.getAccount() != null
                                        && id.equals(r.getAccount().getId())
                                        && r.getState() == state);
                    }
                    case "findByIdAndAccountIdForUpdate" -> {
                        UUID roundId = (UUID) args[0];
                        UUID id = (UUID) args[1];
                        store.acquireRoundLock(roundId);
                        BlackjackRound round = store.roundsById.get(roundId);
                        if (round != null && round.getAccount() != null && id.equals(round.getAccount().getId())) {
                            yield Optional.of(round);
                        }
                        yield Optional.empty();
                    }
                    case "saveAndFlush" -> {
                        BlackjackRound round = (BlackjackRound) args[0];
                        if (round.getCreatedAt() == null) {
                            setField(round, "createdAt", Instant.now());
                        }
                        store.saveBlackjackRound(round);
                        yield round;
                    }
                    default -> throw new UnsupportedOperationException("Unexpected BlackjackRoundRepository call: " + method.getName());
                }
        );
    }

    private OutboxEventRepository createOutboxRepositoryProxy() {
        return (OutboxEventRepository) Proxy.newProxyInstance(
                OutboxEventRepository.class.getClassLoader(),
                new Class<?>[]{OutboxEventRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "saveAndFlush" -> {
                        OutboxEvent event = (OutboxEvent) args[0];
                        store.addOutboxEvent(event);
                        yield event;
                    }
                    case "countByStatus" -> 0L;
                    default -> throw new UnsupportedOperationException("Unexpected OutboxEventRepository call: " + method.getName());
                }
        );
    }

    private DeadLetterEventRepository createDlqRepositoryProxy() {
        return (DeadLetterEventRepository) Proxy.newProxyInstance(
                DeadLetterEventRepository.class.getClassLoader(),
                new Class<?>[]{DeadLetterEventRepository.class},
                (proxy, method, args) -> "count".equals(method.getName()) ? 0L : null
        );
    }

    private static void setField(Object target, String fieldName, Object value) {
        try {
            Field field = target.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Failed to set field " + fieldName, ex);
        }
    }

    /**
     * Simulates PostgreSQL PESSIMISTIC_WRITE row locks and transactional rollback semantics in memory.
     */
    private static final class TransactionalInMemoryStore {
        private final Map<UUID, Account> accounts = new ConcurrentHashMap<>();
        private final List<WalletTransaction> walletTransactions = Collections.synchronizedList(new ArrayList<>());
        private final Map<UUID, GameSeed> seedsByAccount = new ConcurrentHashMap<>();
        private final List<DiceBet> diceBets = Collections.synchronizedList(new ArrayList<>());
        private final Map<UUID, BlackjackRound> roundsById = new ConcurrentHashMap<>();
        private final List<OutboxEvent> outboxEvents = Collections.synchronizedList(new ArrayList<>());

        private final Map<UUID, ReentrantLock> accountLocks = new ConcurrentHashMap<>();
        private final Map<UUID, ReentrantLock> seedLocks = new ConcurrentHashMap<>();
        private final Map<UUID, ReentrantLock> roundLocks = new ConcurrentHashMap<>();

        private final ThreadLocal<TransactionContext> currentTx = new ThreadLocal<>();

        <T> T runInTransaction(Callable<T> action) throws Exception {
            if (currentTx.get() != null) {
                return action.call();
            }
            TransactionContext tx = new TransactionContext();
            currentTx.set(tx);
            try {
                return action.call();
            } catch (Throwable t) {
                tx.rollback();
                if (t instanceof Exception ex) {
                    throw ex;
                }
                if (t instanceof Error err) {
                    throw err;
                }
                throw new RuntimeException(t);
            } finally {
                tx.releaseLocks();
                currentTx.remove();
            }
        }

        void acquireAccountLock(UUID accountId) {
            acquireLock(accountLocks.computeIfAbsent(accountId, id -> new ReentrantLock()));
        }

        void acquireSeedLock(UUID accountId) {
            acquireLock(seedLocks.computeIfAbsent(accountId, id -> new ReentrantLock()));
        }

        void acquireRoundLock(UUID roundId) {
            acquireLock(roundLocks.computeIfAbsent(roundId, id -> new ReentrantLock()));
        }

        private void acquireLock(ReentrantLock lock) {
            TransactionContext tx = currentTx.get();
            if (tx != null) {
                tx.acquire(lock);
            }
        }

        void addWalletTransaction(WalletTransaction txRecord) {
            walletTransactions.add(txRecord);
            TransactionContext tx = currentTx.get();
            if (tx != null) {
                tx.onRollback(() -> walletTransactions.remove(txRecord));
            }
        }

        void saveSeed(GameSeed seed) {
            UUID accId = seed.getAccount().getId();
            GameSeed previous = seedsByAccount.get(accId);
            long prevNonce = previous != null ? previous.getNonce() : seed.getNonce();
            seedsByAccount.put(accId, seed);
            TransactionContext tx = currentTx.get();
            if (tx != null) {
                tx.onRollback(() -> {
                    if (previous == null) {
                        seedsByAccount.remove(accId);
                    } else {
                        previous.setNonce(prevNonce);
                        seedsByAccount.put(accId, previous);
                    }
                });
            }
        }

        void addDiceBet(DiceBet bet) {
            diceBets.add(bet);
            TransactionContext tx = currentTx.get();
            if (tx != null) {
                tx.onRollback(() -> diceBets.remove(bet));
            }
        }

        void saveBlackjackRound(BlackjackRound round) {
            BlackjackRound previous = roundsById.put(round.getId(), round);
            TransactionContext tx = currentTx.get();
            if (tx != null) {
                tx.onRollback(() -> {
                    if (previous == null) {
                        roundsById.remove(round.getId());
                    } else {
                        roundsById.put(round.getId(), previous);
                    }
                });
            }
        }

        void addOutboxEvent(OutboxEvent event) {
            outboxEvents.add(event);
            TransactionContext tx = currentTx.get();
            if (tx != null) {
                tx.onRollback(() -> outboxEvents.remove(event));
            }
        }
    }

    private static final class TransactionContext {
        private final List<ReentrantLock> acquiredLocks = new ArrayList<>();
        private final List<Runnable> rollbackActions = new ArrayList<>();

        void acquire(ReentrantLock lock) {
            if (!lock.isHeldByCurrentThread()) {
                lock.lock();
                acquiredLocks.add(lock);
            }
        }

        void onRollback(Runnable action) {
            rollbackActions.add(action);
        }

        void rollback() {
            for (int i = rollbackActions.size() - 1; i >= 0; i--) {
                rollbackActions.get(i).run();
            }
        }

        void releaseLocks() {
            for (int i = acquiredLocks.size() - 1; i >= 0; i--) {
                ReentrantLock lock = acquiredLocks.get(i);
                if (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            }
        }
    }
}

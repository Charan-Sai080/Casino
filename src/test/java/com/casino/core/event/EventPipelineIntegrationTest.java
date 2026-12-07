package com.casino.core.event;

import com.casino.core.domain.Account;
import com.casino.core.event.worker.AuditLog;
import com.casino.core.event.worker.AuditLogRepository;
import com.casino.core.event.worker.AuditWorkerService;
import com.casino.core.event.worker.DeadLetterEventRepository;
import com.casino.core.event.worker.IdempotentEventExecutor;
import com.casino.core.event.worker.LeaderboardEntryDto;
import com.casino.core.event.worker.LeaderboardMetric;
import com.casino.core.event.worker.LeaderboardQueryService;
import com.casino.core.event.worker.LeaderboardWorkerService;
import com.casino.core.event.worker.PlayerStats;
import com.casino.core.event.worker.PlayerStatsRepository;
import com.casino.core.event.worker.ProcessedEvent;
import com.casino.core.event.worker.ProcessedEventRepository;
import com.casino.core.event.worker.StatsWorkerService;
import com.casino.core.fairness.GameSeed;
import com.casino.core.fairness.GameSeedRepository;
import com.casino.core.fairness.ProvablyFairService;
import com.casino.core.fairness.SeedConsumption;
import com.casino.core.fairness.SeedService;
import com.casino.core.game.GameSettlementService;
import com.casino.core.game.GameType;
import com.casino.core.game.dice.DiceBet;
import com.casino.core.game.dice.DiceBetRepository;
import com.casino.core.game.dice.DiceCondition;
import com.casino.core.game.dice.DiceGameEngine;
import com.casino.core.game.dice.dto.DiceBetRequest;
import com.casino.core.game.dice.dto.DiceBetResponse;
import com.casino.core.observability.CasinoMetricsRegistry;
import com.casino.core.repository.AccountRepository;
import com.casino.core.ws.WebSocketPresenceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.redis.core.DefaultTypedTuple;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventPipelineIntegrationTest {

    private static final String TEST_SERVER_SEED = "a".repeat(64);
    private static final String TEST_SERVER_SEED_HASH = "b".repeat(64);
    private static final String TEST_CLIENT_SEED = "pipeline-client-seed";

    private UUID accountId;
    private ObjectMapper objectMapper;
    private Map<UUID, OutboxEvent> outboxStore;
    private List<CapturedMessage> capturedMessages;
    private Set<String> processedKeys;
    private Map<String, PlayerStats> statsStore;
    private List<AuditLog> auditLogs;
    private Map<String, Map<String, Double>> redisZSets;

    private DiceGameEngine diceGameEngine;
    private OutboxRelayService outboxRelayService;
    private StatsWorkerService statsWorkerService;
    private LeaderboardWorkerService leaderboardWorkerService;
    private LeaderboardQueryService leaderboardQueryService;
    private AuditWorkerService auditWorkerService;

    @BeforeEach
    void setUp() throws Exception {
        accountId = UUID.randomUUID();
        UUID seedId = UUID.randomUUID();

        objectMapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        outboxStore = new LinkedHashMap<>();
        capturedMessages = new ArrayList<>();
        processedKeys = new LinkedHashSet<>();
        statsStore = new LinkedHashMap<>();
        auditLogs = new ArrayList<>();
        redisZSets = new HashMap<>();

        Account accountRef = new Account();
        setField(accountRef, "id", accountId);

        GameSeed seedRef = new GameSeed();
        seedRef.setId(seedId);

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
                (proxy, method, args) -> {
                    if ("saveAndFlush".equals(method.getName())) {
                        DiceBet bet = (DiceBet) args[0];
                        if (bet.getCreatedAt() == null) {
                            bet.setCreatedAt(Instant.now());
                        }
                        return bet;
                    }
                    throw new UnsupportedOperationException("Unexpected DiceBetRepository call: " + method.getName());
                }
        );

        OutboxEventRepository outboxEventRepository = (OutboxEventRepository) Proxy.newProxyInstance(
                OutboxEventRepository.class.getClassLoader(),
                new Class<?>[]{OutboxEventRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "save", "saveAndFlush" -> {
                        OutboxEvent event = (OutboxEvent) args[0];
                        outboxStore.put(event.getId(), event);
                        yield event;
                    }
                    case "findByIdForUpdate" -> Optional.ofNullable(outboxStore.get((UUID) args[0]));
                    case "findDuePendingBatchForUpdate" -> {
                        Instant now = (Instant) args[0];
                        int limit = (Integer) args[1];
                        yield outboxStore.values().stream()
                                .filter(e -> e.getStatus() == OutboxStatus.PENDING)
                                .filter(e -> e.getNextAttemptAt() == null || !e.getNextAttemptAt().isAfter(now))
                                .limit(limit)
                                .toList();
                    }
                    case "countByStatus" -> {
                        OutboxStatus status = (OutboxStatus) args[0];
                        yield outboxStore.values().stream()
                                .filter(e -> e.getStatus() == status)
                                .count();
                    }
                    case "findByStatus" -> {
                        OutboxStatus status = (OutboxStatus) args[0];
                        yield outboxStore.values().stream()
                                .filter(e -> e.getStatus() == status)
                                .toList();
                    }
                    default -> throw new UnsupportedOperationException("Unexpected OutboxEventRepository call: " + method.getName());
                }
        );

        PlatformTransactionManager txManager = new NoOpTransactionManager();
        CapturingRabbitTemplate rabbitTemplate = new CapturingRabbitTemplate(capturedMessages);
        outboxRelayService = new OutboxRelayService(outboxEventRepository, singleProvider(rabbitTemplate), txManager);

        // Simulate Spring AFTER_COMMIT triggering OutboxRelayService immediately after DomainEventPublisher saves
        ApplicationEventPublisher appEventPublisher = event -> {
            if (event instanceof OutboxCreatedEvent created) {
                outboxRelayService.onOutboxCreated(created);
            }
        };

        DomainEventPublisher domainEventPublisher = new DomainEventPublisher(
                outboxEventRepository,
                objectMapper,
                appEventPublisher
        );

        GameSettlementService settlementService = new GameSettlementService(null) {
            @Override
            public BigDecimal debitBet(UUID accId, BigDecimal betAmount, GameType gameType, UUID roundId, String idempotencyKey) {
                return new BigDecimal("900.0000");
            }

            @Override
            public BigDecimal creditWin(UUID accId, BigDecimal payout, GameType gameType, UUID roundId, String baseIdempotencyKey) {
                return new BigDecimal("998.0000");
            }
        };

        SeedService seedService = new SeedService(null, null, null) {
            @Override
            public SeedConsumption consumeNextNonce(UUID accId) {
                return new SeedConsumption(seedId, TEST_SERVER_SEED, TEST_SERVER_SEED_HASH, TEST_CLIENT_SEED, 0L);
            }
        };

        ProvablyFairService provablyFairService = new ProvablyFairService() {
            @Override
            public BigDecimal deriveDiceRoll(String serverSeed, String clientSeed, long nonce) {
                return new BigDecimal("25.00"); // < 50.00 UNDER -> WIN
            }
        };

        DeadLetterEventRepository dlqRepo = (DeadLetterEventRepository) Proxy.newProxyInstance(
                DeadLetterEventRepository.class.getClassLoader(),
                new Class<?>[]{DeadLetterEventRepository.class},
                (proxy, method, args) -> "count".equals(method.getName()) ? 0L : null
        );
        CasinoMetricsRegistry metricsRegistry = new CasinoMetricsRegistry(
                new WebSocketPresenceService(),
                outboxEventRepository,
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

        ProcessedEventRepository processedEventRepository = (ProcessedEventRepository) Proxy.newProxyInstance(
                ProcessedEventRepository.class.getClassLoader(),
                new Class<?>[]{ProcessedEventRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "existsByConsumerGroupAndEventId" ->
                            processedKeys.contains(args[0] + ":" + args[1]);
                    case "saveAndFlush" -> {
                        ProcessedEvent pe = (ProcessedEvent) args[0];
                        processedKeys.add(pe.getConsumerGroup() + ":" + pe.getEventId());
                        yield pe;
                    }
                    default -> throw new UnsupportedOperationException("Unexpected ProcessedEventRepository call: " + method.getName());
                }
        );

        IdempotentEventExecutor idempotentEventExecutor = new IdempotentEventExecutor(processedEventRepository, txManager);

        PlayerStatsRepository playerStatsRepository = (PlayerStatsRepository) Proxy.newProxyInstance(
                PlayerStatsRepository.class.getClassLoader(),
                new Class<?>[]{PlayerStatsRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "findByAccountIdAndGameTypeForUpdate" ->
                            Optional.ofNullable(statsStore.get(args[0] + ":" + args[1]));
                    case "saveAndFlush" -> {
                        PlayerStats stats = (PlayerStats) args[0];
                        statsStore.put(stats.getAccountId() + ":" + stats.getGameType(), stats);
                        yield stats;
                    }
                    case "findByAccountIdOrderByGameTypeAsc" -> {
                        UUID accId = (UUID) args[0];
                        yield statsStore.values().stream()
                                .filter(s -> accId.equals(s.getAccountId()))
                                .sorted(Comparator.comparing(s -> s.getGameType().name()))
                                .toList();
                    }
                    default -> throw new UnsupportedOperationException("Unexpected PlayerStatsRepository call: " + method.getName());
                }
        );

        AuditLogRepository auditLogRepository = (AuditLogRepository) Proxy.newProxyInstance(
                AuditLogRepository.class.getClassLoader(),
                new Class<?>[]{AuditLogRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "saveAndFlush" -> {
                        AuditLog log = (AuditLog) args[0];
                        if (log.getRecordedAt() == null) {
                            log.setRecordedAt(Instant.now());
                        }
                        auditLogs.add(log);
                        yield log;
                    }
                    case "findByAccountIdOrderByOccurredAtDesc" -> {
                        UUID accId = (UUID) args[0];
                        Pageable pageable = (Pageable) args[1];
                        List<AuditLog> filtered = auditLogs.stream()
                                .filter(l -> accId.equals(l.getAccountId()))
                                .sorted(Comparator.comparing(AuditLog::getOccurredAt).reversed())
                                .toList();
                        yield new PageImpl<>(filtered, pageable, filtered.size());
                    }
                    default -> throw new UnsupportedOperationException("Unexpected AuditLogRepository call: " + method.getName());
                }
        );

        @SuppressWarnings("unchecked")
        ZSetOperations<String, String> zSetOps = (ZSetOperations<String, String>) Proxy.newProxyInstance(
                ZSetOperations.class.getClassLoader(),
                new Class<?>[]{ZSetOperations.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "incrementScore" -> {
                        String key = (String) args[0];
                        String member = (String) args[1];
                        double delta = ((Number) args[2]).doubleValue();
                        Map<String, Double> scores = redisZSets.computeIfAbsent(key, k -> new HashMap<>());
                        double updated = scores.getOrDefault(member, 0.0) + delta;
                        scores.put(member, updated);
                        yield updated;
                    }
                    case "reverseRangeWithScores" -> {
                        String key = (String) args[0];
                        long start = (Long) args[1];
                        long end = (Long) args[2];
                        Map<String, Double> scores = redisZSets.getOrDefault(key, Map.of());
                        Set<ZSetOperations.TypedTuple<String>> result = new LinkedHashSet<>();
                        scores.entrySet().stream()
                                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                                .skip(start)
                                .limit((end - start) + 1)
                                .forEach(e -> result.add(new DefaultTypedTuple<>(e.getKey(), e.getValue())));
                        yield result;
                    }
                    default -> throw new UnsupportedOperationException("Unexpected ZSetOperations call: " + method.getName());
                }
        );

        StringRedisTemplate redisTemplate = new StringRedisTemplate() {
            @Override
            public ZSetOperations<String, String> opsForZSet() {
                return zSetOps;
            }
        };

        statsWorkerService = new StatsWorkerService(idempotentEventExecutor, playerStatsRepository);
        leaderboardWorkerService = new LeaderboardWorkerService(idempotentEventExecutor, redisTemplate);
        leaderboardQueryService = new LeaderboardQueryService(redisTemplate, playerStatsRepository);
        auditWorkerService = new AuditWorkerService(idempotentEventExecutor, auditLogRepository, objectMapper);
    }

    @Test
    void endToEndPipelineUpdatesStatsLeaderboardAuditAndIsIdempotentOnDuplicateDelivery() throws Exception {
        // 1. Play Dice game -> persists OutboxEvent and relays via AFTER_COMMIT to stub RabbitTemplate
        DiceBetRequest request = new DiceBetRequest(
                new BigDecimal("100.00"),
                new BigDecimal("50.00"),
                DiceCondition.UNDER
        );
        DiceBetResponse response = diceGameEngine.play(accountId, request, "e2e-dice-key-1");

        assertTrue(response.won());
        assertEquals(1, outboxStore.size());
        OutboxEvent outbox = outboxStore.values().iterator().next();
        assertEquals(OutboxStatus.SENT, outbox.getStatus());
        assertNotNull(outbox.getPublishedAt());
        assertEquals("game.resolved.dice", outbox.getRoutingKey());

        assertEquals(1, capturedMessages.size());
        CapturedMessage sent = capturedMessages.get(0);
        assertEquals(RabbitEventConfig.EVENTS_EXCHANGE, sent.exchange());
        assertEquals("game.resolved.dice", sent.routingKey());

        // 2. Deserialize RabbitMQ JSON Message into GameResolvedEvent and dispatch to all 3 workers
        String json = new String(sent.message().getBody(), StandardCharsets.UTF_8);
        GameResolvedEvent event = objectMapper.readValue(json, GameResolvedEvent.class);

        assertEquals(outbox.getEventId(), event.eventId());
        assertEquals(response.betId(), event.aggregateId());
        assertEquals(accountId, event.payload().accountId());
        assertEquals(GameType.DICE, event.payload().gameType());

        statsWorkerService.handleGameResolved(event);
        leaderboardWorkerService.handleGameResolved(event);
        boolean firstAudit = auditWorkerService.handleGameResolved(event);
        assertTrue(firstAudit);

        // 3. Verify PlayerStats
        List<PlayerStats> statsList = statsWorkerService.getStatsForAccount(accountId);
        assertEquals(1, statsList.size());
        PlayerStats diceStats = statsList.get(0);
        assertEquals(1L, diceStats.getTotalBets());
        assertEquals(1L, diceStats.getTotalWins());
        assertEquals(0, new BigDecimal("100.0000").compareTo(diceStats.getTotalWagered()));
        assertEquals(0, response.payout().compareTo(diceStats.getTotalPayout()));
        BigDecimal expectedNetProfit = response.payout().subtract(new BigDecimal("100.0000"));
        assertEquals(0, expectedNetProfit.compareTo(diceStats.getNetProfit()));
        assertEquals(0, response.payout().compareTo(diceStats.getBiggestPayout()));

        // 4. Verify Redis ZSET LeaderboardQueryService
        List<LeaderboardEntryDto> profitBoard = leaderboardQueryService.getTopLeaderboard(LeaderboardMetric.NET_PROFIT, 10);
        assertEquals(1, profitBoard.size());
        assertEquals(1, profitBoard.get(0).rank());
        assertEquals(accountId, profitBoard.get(0).accountId());
        assertEquals(0, expectedNetProfit.compareTo(profitBoard.get(0).score()));

        List<LeaderboardEntryDto> wageredBoard = leaderboardQueryService.getTopLeaderboard(LeaderboardMetric.WAGERED, 10);
        assertEquals(1, wageredBoard.size());
        assertEquals(0, new BigDecimal("100.0000").compareTo(wageredBoard.get(0).score()));

        // 5. Verify AuditLog
        assertEquals(1, auditLogs.size());
        AuditLog audit = auditLogs.get(0);
        assertEquals(event.eventId(), audit.getEventId());
        assertEquals(accountId, audit.getAccountId());
        assertEquals(GameType.DICE, audit.getGameType());

        // 6. Duplicate delivery of the exact same GameResolvedEvent must NOT double-count
        statsWorkerService.handleGameResolved(event);
        leaderboardWorkerService.handleGameResolved(event);
        boolean duplicateAudit = auditWorkerService.handleGameResolved(event);
        assertFalse(duplicateAudit);

        PlayerStats statsAfterDup = statsWorkerService.getStatsForAccount(accountId).get(0);
        assertEquals(1L, statsAfterDup.getTotalBets());
        assertEquals(1L, statsAfterDup.getTotalWins());
        assertEquals(0, new BigDecimal("100.0000").compareTo(statsAfterDup.getTotalWagered()));
        assertEquals(0, expectedNetProfit.compareTo(statsAfterDup.getNetProfit()));

        List<LeaderboardEntryDto> profitAfterDup = leaderboardQueryService.getTopLeaderboard(LeaderboardMetric.NET_PROFIT, 10);
        assertEquals(0, expectedNetProfit.compareTo(profitAfterDup.get(0).score()));
        List<LeaderboardEntryDto> wageredAfterDup = leaderboardQueryService.getTopLeaderboard(LeaderboardMetric.WAGERED, 10);
        assertEquals(0, new BigDecimal("100.0000").compareTo(wageredAfterDup.get(0).score()));

        assertEquals(1, auditLogs.size());
    }

    private record CapturedMessage(String exchange, String routingKey, Message message) {
    }

    private static final class CapturingRabbitTemplate extends RabbitTemplate {
        private final List<CapturedMessage> captured;

        private CapturingRabbitTemplate(List<CapturedMessage> captured) {
            this.captured = captured;
        }

        @Override
        public void send(String exchange, String routingKey, Message message) {
            captured.add(new CapturedMessage(exchange, routingKey, message));
        }
    }

    private static final class NoOpTransactionManager extends AbstractPlatformTransactionManager {
        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }
    }

    private static <T> ObjectProvider<T> singleProvider(T instance) {
        return new ObjectProvider<>() {
            @Override
            public T getObject() throws BeansException {
                return instance;
            }

            @Override
            public T getObject(Object... args) throws BeansException {
                return instance;
            }

            @Override
            public T getIfAvailable() throws BeansException {
                return instance;
            }

            @Override
            public T getIfUnique() throws BeansException {
                return instance;
            }

            @Override
            public Iterator<T> iterator() {
                return List.of(instance).iterator();
            }
        };
    }

    private static void setField(Object target, String fieldName, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }
}

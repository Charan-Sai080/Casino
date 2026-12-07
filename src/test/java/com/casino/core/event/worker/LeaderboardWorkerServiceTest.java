package com.casino.core.event.worker;

import com.casino.core.event.GameResolvedEvent;
import com.casino.core.event.GameResolvedPayload;
import com.casino.core.game.GameType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LeaderboardWorkerServiceTest {

    private Set<String> processedKeys;
    private Map<String, Map<String, Double>> zsets;
    private boolean failRedis;
    private LeaderboardWorkerService leaderboardWorkerService;

    @BeforeEach
    void setUp() {
        processedKeys = new HashSet<>();
        zsets = new HashMap<>();
        failRedis = false;

        ProcessedEventRepository processedEventRepository = (ProcessedEventRepository) Proxy.newProxyInstance(
                ProcessedEventRepository.class.getClassLoader(),
                new Class<?>[]{ProcessedEventRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "existsByConsumerGroupAndEventId" ->
                            processedKeys.contains(args[0] + ":" + args[1]);
                    case "saveAndFlush" -> {
                        ProcessedEvent event = (ProcessedEvent) args[0];
                        processedKeys.add(event.getConsumerGroup() + ":" + event.getEventId());
                        yield event;
                    }
                    default -> throw new UnsupportedOperationException("Unexpected call: " + method.getName());
                }
        );

        AbstractPlatformTransactionManager txManager = new AbstractPlatformTransactionManager() {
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
        };

        @SuppressWarnings("unchecked")
        ZSetOperations<String, String> zSetOps = (ZSetOperations<String, String>) Proxy.newProxyInstance(
                ZSetOperations.class.getClassLoader(),
                new Class<?>[]{ZSetOperations.class},
                (proxy, method, args) -> {
                    if ("incrementScore".equals(method.getName())) {
                        if (failRedis) {
                            throw new RedisConnectionFailureException("Redis connection refused");
                        }
                        String key = (String) args[0];
                        String member = (String) args[1];
                        double delta = (Double) args[2];
                        Map<String, Double> scores = zsets.computeIfAbsent(key, k -> new HashMap<>());
                        return scores.merge(member, delta, Double::sum);
                    }
                    throw new UnsupportedOperationException("Unexpected call: " + method.getName());
                }
        );

        StringRedisTemplate redisTemplate = new StringRedisTemplate() {
            @Override
            public ZSetOperations<String, String> opsForZSet() {
                return zSetOps;
            }
        };

        IdempotentEventExecutor executor = new IdempotentEventExecutor(processedEventRepository, txManager);
        leaderboardWorkerService = new LeaderboardWorkerService(executor, redisTemplate);
    }

    @Test
    void incrementsNetProfitAndWageredScoresAndSkipsDuplicates() {
        UUID accountId = UUID.randomUUID();
        GameResolvedEvent winEvent = GameResolvedEvent.of(new GameResolvedPayload(
                UUID.randomUUID(),
                accountId,
                GameType.BLACKJACK,
                new BigDecimal("100.0000"),
                new BigDecimal("250.0000"),
                new BigDecimal("150.0000"),
                true,
                "PLAYER_BLACKJACK",
                Instant.parse("2026-12-07T07:10:00Z")
        ));

        GameResolvedEvent lossEvent = GameResolvedEvent.of(new GameResolvedPayload(
                UUID.randomUUID(),
                accountId,
                GameType.DICE,
                new BigDecimal("40.0000"),
                BigDecimal.ZERO,
                new BigDecimal("-40.0000"),
                false,
                "LOSS",
                Instant.parse("2026-12-07T07:12:00Z")
        ));

        leaderboardWorkerService.handleGameResolved(winEvent);
        leaderboardWorkerService.handleGameResolved(winEvent); // duplicate ignored
        leaderboardWorkerService.handleGameResolved(lossEvent);

        String member = accountId.toString();
        assertEquals(110.0d, zsets.get(LeaderboardMetric.NET_PROFIT.redisKey()).get(member), 0.0001d);
        assertEquals(140.0d, zsets.get(LeaderboardMetric.WAGERED.redisKey()).get(member), 0.0001d);
    }

    @Test
    void toleratesRedisOutageInDegradedModeWithoutThrowing() {
        failRedis = true;
        GameResolvedEvent event = GameResolvedEvent.of(new GameResolvedPayload(
                UUID.randomUUID(),
                UUID.randomUUID(),
                GameType.DICE,
                new BigDecimal("50.0000"),
                new BigDecimal("100.0000"),
                new BigDecimal("50.0000"),
                true,
                "WIN",
                Instant.parse("2026-12-07T07:20:00Z")
        ));

        assertDoesNotThrow(() -> leaderboardWorkerService.handleGameResolved(event));
        assertTrue(processedKeys.contains(LeaderboardWorkerService.CONSUMER_GROUP + ":" + event.eventId()));
        assertTrue(zsets.isEmpty());
    }
}

package com.casino.core.event.worker;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.DefaultTypedTuple;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LeaderboardQueryServiceTest {

    private Set<ZSetOperations.TypedTuple<String>> redisResult;
    private boolean failRedis;
    private List<LeaderboardAggregateProjection> dbNetProfitRows;
    private List<LeaderboardAggregateProjection> dbWageredRows;
    private boolean dbQueried;
    private LeaderboardQueryService queryService;

    @BeforeEach
    void setUp() {
        redisResult = new LinkedHashSet<>();
        failRedis = false;
        dbNetProfitRows = List.of();
        dbWageredRows = List.of();
        dbQueried = false;

        @SuppressWarnings("unchecked")
        ZSetOperations<String, String> zSetOps = (ZSetOperations<String, String>) Proxy.newProxyInstance(
                ZSetOperations.class.getClassLoader(),
                new Class<?>[]{ZSetOperations.class},
                (proxy, method, args) -> {
                    if ("reverseRangeWithScores".equals(method.getName())) {
                        if (failRedis) {
                            throw new RedisConnectionFailureException("Redis down");
                        }
                        return redisResult;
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

        PlayerStatsRepository playerStatsRepository = (PlayerStatsRepository) Proxy.newProxyInstance(
                PlayerStatsRepository.class.getClassLoader(),
                new Class<?>[]{PlayerStatsRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "findTopByNetProfit" -> {
                        dbQueried = true;
                        Pageable pageable = (Pageable) args[0];
                        yield dbNetProfitRows.stream().limit(pageable.getPageSize()).toList();
                    }
                    case "findTopByTotalWagered" -> {
                        dbQueried = true;
                        Pageable pageable = (Pageable) args[0];
                        yield dbWageredRows.stream().limit(pageable.getPageSize()).toList();
                    }
                    default -> throw new UnsupportedOperationException("Unexpected call: " + method.getName());
                }
        );

        queryService = new LeaderboardQueryService(redisTemplate, playerStatsRepository);
    }

    @Test
    void returnsOrderedRedisEntriesAndSkipsMalformedMembers() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        redisResult.add(new DefaultTypedTuple<>(first.toString(), 420.5));
        redisResult.add(new DefaultTypedTuple<>("not-a-uuid", 300.0));
        redisResult.add(new DefaultTypedTuple<>(second.toString(), 125.25));

        List<LeaderboardEntryDto> entries = queryService.getTopLeaderboard(LeaderboardMetric.NET_PROFIT, 10);

        assertEquals(2, entries.size());
        assertEquals(new LeaderboardEntryDto(1, first, new BigDecimal("420.5000")), entries.get(0));
        assertEquals(new LeaderboardEntryDto(2, second, new BigDecimal("125.2500")), entries.get(1));
        assertTrue(!dbQueried);
    }

    @Test
    void fallsBackToPostgresWhenRedisIsEmpty() {
        UUID topPlayer = UUID.randomUUID();
        UUID runnerUp = UUID.randomUUID();
        dbWageredRows = List.of(
                projection(topPlayer, new BigDecimal("1500.00")),
                projection(runnerUp, new BigDecimal("800.1234"))
        );

        List<LeaderboardEntryDto> entries = queryService.getTopLeaderboard(LeaderboardMetric.WAGERED, 5);

        assertTrue(dbQueried);
        assertEquals(2, entries.size());
        assertEquals(new LeaderboardEntryDto(1, topPlayer, new BigDecimal("1500.0000")), entries.get(0));
        assertEquals(new LeaderboardEntryDto(2, runnerUp, new BigDecimal("800.1234")), entries.get(1));
    }

    @Test
    void fallsBackToPostgresWhenRedisThrows() {
        failRedis = true;
        UUID leader = UUID.randomUUID();
        dbNetProfitRows = List.of(projection(leader, new BigDecimal("99.5")));

        List<LeaderboardEntryDto> entries = queryService.getTopLeaderboard(LeaderboardMetric.NET_PROFIT, 10);

        assertTrue(dbQueried);
        assertEquals(1, entries.size());
        assertEquals(new LeaderboardEntryDto(1, leader, new BigDecimal("99.5000")), entries.get(0));
    }

    @Test
    void rejectsInvalidMetricOrLimit() {
        assertThrows(IllegalArgumentException.class, () -> queryService.getTopLeaderboard(null, 10));
        assertThrows(IllegalArgumentException.class, () -> queryService.getTopLeaderboard(LeaderboardMetric.NET_PROFIT, 0));
        assertThrows(IllegalArgumentException.class, () -> queryService.getTopLeaderboard(LeaderboardMetric.WAGERED, 101));
    }

    private static LeaderboardAggregateProjection projection(UUID accountId, BigDecimal score) {
        return new LeaderboardAggregateProjection() {
            @Override
            public UUID getAccountId() {
                return accountId;
            }

            @Override
            public BigDecimal getScore() {
                return score;
            }
        };
    }
}

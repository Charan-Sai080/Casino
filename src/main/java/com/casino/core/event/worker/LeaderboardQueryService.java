package com.casino.core.event.worker;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Reads top-N leaderboard rankings from Redis sorted sets with automatic PostgreSQL fallback.
 */
@Service
public class LeaderboardQueryService {

    private static final Logger log = LoggerFactory.getLogger(LeaderboardQueryService.class);
    private static final int MAX_LIMIT = 100;

    private final StringRedisTemplate redisTemplate;
    private final PlayerStatsRepository playerStatsRepository;

    public LeaderboardQueryService(
            StringRedisTemplate redisTemplate,
            PlayerStatsRepository playerStatsRepository
    ) {
        this.redisTemplate = redisTemplate;
        this.playerStatsRepository = playerStatsRepository;
    }

    @Transactional(readOnly = true)
    public List<LeaderboardEntryDto> getTopLeaderboard(LeaderboardMetric metric, int limit) {
        if (metric == null) {
            throw new IllegalArgumentException("metric must not be null");
        }
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_LIMIT);
        }

        List<LeaderboardEntryDto> redisEntries = readFromRedis(metric, limit);
        if (!redisEntries.isEmpty()) {
            return redisEntries;
        }

        return readFromDatabase(metric, limit);
    }

    private List<LeaderboardEntryDto> readFromRedis(LeaderboardMetric metric, int limit) {
        try {
            Set<ZSetOperations.TypedTuple<String>> tuples =
                    redisTemplate.opsForZSet().reverseRangeWithScores(metric.redisKey(), 0, limit - 1L);
            if (tuples == null || tuples.isEmpty()) {
                return List.of();
            }

            List<LeaderboardEntryDto> entries = new ArrayList<>(tuples.size());
            int rank = 1;
            for (ZSetOperations.TypedTuple<String> tuple : tuples) {
                if (tuple == null || tuple.getValue() == null || tuple.getScore() == null) {
                    continue;
                }
                double rawScore = tuple.getScore();
                if (!Double.isFinite(rawScore)) {
                    continue;
                }
                UUID accountId;
                try {
                    accountId = UUID.fromString(tuple.getValue());
                } catch (IllegalArgumentException ex) {
                    log.warn("Skipping malformed leaderboard member '{}' in {}", tuple.getValue(), metric.redisKey());
                    continue;
                }
                BigDecimal score = BigDecimal.valueOf(rawScore).setScale(4, RoundingMode.HALF_EVEN);
                entries.add(new LeaderboardEntryDto(rank++, accountId, score));
            }
            return entries;
        } catch (RuntimeException ex) {
            log.warn("Redis unavailable while querying leaderboard {}; falling back to PostgreSQL", metric, ex);
            return List.of();
        }
    }

    private List<LeaderboardEntryDto> readFromDatabase(LeaderboardMetric metric, int limit) {
        PageRequest pageRequest = PageRequest.of(0, limit);
        List<LeaderboardAggregateProjection> rows = switch (metric) {
            case NET_PROFIT -> playerStatsRepository.findTopByNetProfit(pageRequest);
            case WAGERED -> playerStatsRepository.findTopByTotalWagered(pageRequest);
        };
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }

        List<LeaderboardEntryDto> entries = new ArrayList<>(rows.size());
        int rank = 1;
        for (LeaderboardAggregateProjection row : rows) {
            if (row == null || row.getAccountId() == null) {
                continue;
            }
            BigDecimal score = row.getScore() != null
                    ? row.getScore().setScale(4, RoundingMode.HALF_EVEN)
                    : BigDecimal.ZERO.setScale(4, RoundingMode.HALF_EVEN);
            entries.add(new LeaderboardEntryDto(rank++, row.getAccountId(), score));
        }
        return entries;
    }
}

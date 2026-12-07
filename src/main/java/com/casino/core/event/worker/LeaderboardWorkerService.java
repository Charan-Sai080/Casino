package com.casino.core.event.worker;

import com.casino.core.event.GameResolvedEvent;
import com.casino.core.event.GameResolvedPayload;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.stereotype.Service;

import java.util.Objects;

/**
 * Idempotent consumer worker that updates Redis sorted-set leaderboards on resolved games.
 * Redis outages are logged and tolerated in degraded mode so DB stats remain unaffected.
 */
@Service
public class LeaderboardWorkerService {

    public static final String CONSUMER_GROUP = "leaderboard-worker";

    private static final Logger log = LoggerFactory.getLogger(LeaderboardWorkerService.class);

    private final IdempotentEventExecutor idempotentEventExecutor;
    private final StringRedisTemplate redisTemplate;

    public LeaderboardWorkerService(
            IdempotentEventExecutor idempotentEventExecutor,
            StringRedisTemplate redisTemplate
    ) {
        this.idempotentEventExecutor = idempotentEventExecutor;
        this.redisTemplate = redisTemplate;
    }

    public void handleGameResolved(GameResolvedEvent event) {
        Objects.requireNonNull(event, "event must not be null");
        Objects.requireNonNull(event.eventId(), "event.eventId must not be null");
        Objects.requireNonNull(event.eventType(), "event.eventType must not be null");
        GameResolvedPayload payload = Objects.requireNonNull(event.payload(), "event.payload must not be null");
        Objects.requireNonNull(payload.accountId(), "payload.accountId must not be null");
        Objects.requireNonNull(payload.betAmount(), "payload.betAmount must not be null");
        Objects.requireNonNull(payload.netProfit(), "payload.netProfit must not be null");

        idempotentEventExecutor.executeIdempotently(
                CONSUMER_GROUP,
                event.eventId(),
                event.eventType(),
                () -> {
                    String member = payload.accountId().toString();
                    try {
                        ZSetOperations<String, String> zSetOps = redisTemplate.opsForZSet();
                        zSetOps.incrementScore(
                                LeaderboardMetric.NET_PROFIT.redisKey(),
                                member,
                                payload.netProfit().doubleValue()
                        );
                        zSetOps.incrementScore(
                                LeaderboardMetric.WAGERED.redisKey(),
                                member,
                                payload.betAmount().doubleValue()
                        );
                    } catch (RuntimeException ex) {
                        log.warn(
                                "Redis unavailable while updating leaderboard for eventId={} accountId={}; continuing in degraded mode",
                                event.eventId(),
                                member,
                                ex
                        );
                    }
                }
        );
    }
}

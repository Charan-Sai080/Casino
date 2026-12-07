package com.casino.core.observability;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;

/**
 * Fixed-window distributed rate limiter backed by Redis atomic counters.
 * Fails open on Redis unavailability so a cache outage never blocks gameplay.
 */
@Service
public class RedisRateLimiterService {

    private static final Logger log = LoggerFactory.getLogger(RedisRateLimiterService.class);
    private static final long KEY_TTL_GRACE_SECONDS = 5L;

    private final StringRedisTemplate redisTemplate;
    private final Clock clock;

    @Autowired
    public RedisRateLimiterService(StringRedisTemplate redisTemplate) {
        this(redisTemplate, Clock.systemUTC());
    }

    public RedisRateLimiterService(StringRedisTemplate redisTemplate, Clock clock) {
        if (redisTemplate == null) {
            throw new IllegalArgumentException("redisTemplate must not be null");
        }
        if (clock == null) {
            throw new IllegalArgumentException("clock must not be null");
        }
        this.redisTemplate = redisTemplate;
        this.clock = clock;
    }

    public RateLimitDecision checkAllowed(RateLimitTier tier, String identity) {
        if (tier == null) {
            throw new IllegalArgumentException("tier must not be null");
        }
        if (identity == null || identity.isBlank()) {
            throw new IllegalArgumentException("identity must not be blank");
        }

        long nowSec = clock.instant().getEpochSecond();
        long bucket = nowSec / tier.windowSeconds();
        long retryAfter = Math.max(1L, tier.windowSeconds() - (nowSec % tier.windowSeconds()));
        String key = "ratelimit:" + tier.name() + ":" + identity + ":" + bucket;

        try {
            Long count = redisTemplate.opsForValue().increment(key);
            if (count == null) {
                return failOpen(tier);
            }
            if (count == 1L) {
                redisTemplate.expire(key, Duration.ofSeconds(tier.windowSeconds() + KEY_TTL_GRACE_SECONDS));
            }
            boolean allowed = count <= tier.maxRequestsPerWindow();
            long remaining = Math.max(0L, tier.maxRequestsPerWindow() - count);
            return new RateLimitDecision(allowed, tier.maxRequestsPerWindow(), remaining, allowed ? 0L : retryAfter);
        } catch (RuntimeException ex) {
            log.warn("Redis rate limiter error for key={}; failing open: {}", key, ex.getMessage());
            return failOpen(tier);
        }
    }

    private static RateLimitDecision failOpen(RateLimitTier tier) {
        return new RateLimitDecision(true, tier.maxRequestsPerWindow(), tier.maxRequestsPerWindow(), 0L);
    }
}

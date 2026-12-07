package com.casino.core.observability;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RedisRateLimiterServiceTest {

    @Test
    void incrementsCounterAndSetsExpireOnlyOnFirstRequestInBucket() {
        RecordingRedisTemplate redisTemplate = new RecordingRedisTemplate();
        MutableClock clock = new MutableClock(Instant.ofEpochSecond(1_700_000_010L)); // 10s into 60s window
        RedisRateLimiterService service = new RedisRateLimiterService(redisTemplate, clock);

        RateLimitDecision first = service.checkAllowed(RateLimitTier.GAMEPLAY_WRITE, "acct:123");
        assertTrue(first.allowed());
        assertEquals(30, first.limit());
        assertEquals(29L, first.remaining());
        assertEquals(0L, first.retryAfterSeconds());

        RateLimitDecision second = service.checkAllowed(RateLimitTier.GAMEPLAY_WRITE, "acct:123");
        assertTrue(second.allowed());
        assertEquals(30, second.limit());
        assertEquals(28L, second.remaining());
        assertEquals(0L, second.retryAfterSeconds());

        assertEquals(1, redisTemplate.expireCalls.size());
        ExpireCall call = redisTemplate.expireCalls.get(0);
        long expectedBucket = 1_700_000_010L / 60L;
        assertEquals("ratelimit:GAMEPLAY_WRITE:acct:123:" + expectedBucket, call.key());
        assertEquals(Duration.ofSeconds(65), call.duration());
    }

    @Test
    void rejectsRequestsAboveLimitWithRetryAfterAndResetsOnBucketRollover() {
        RecordingRedisTemplate redisTemplate = new RecordingRedisTemplate();
        // 1_700_000_040 % 60 == 40 => retryAfter = 20s
        long startEpoch = 1_700_000_040L;
        MutableClock clock = new MutableClock(Instant.ofEpochSecond(startEpoch));
        RedisRateLimiterService service = new RedisRateLimiterService(redisTemplate, clock);

        for (int i = 1; i <= 30; i++) {
            RateLimitDecision decision = service.checkAllowed(RateLimitTier.GAMEPLAY_WRITE, "ip:10.0.0.1");
            assertTrue(decision.allowed(), "Request " + i + " should be allowed");
            assertEquals(30 - i, decision.remaining());
        }

        RateLimitDecision rejected = service.checkAllowed(RateLimitTier.GAMEPLAY_WRITE, "ip:10.0.0.1");
        assertFalse(rejected.allowed());
        assertEquals(30, rejected.limit());
        assertEquals(0L, rejected.remaining());
        assertEquals(60L - (startEpoch % 60L), rejected.retryAfterSeconds());

        // Advance clock into the next 60s window bucket
        clock.setInstant(Instant.ofEpochSecond(startEpoch + 60L));
        RateLimitDecision nextWindow = service.checkAllowed(RateLimitTier.GAMEPLAY_WRITE, "ip:10.0.0.1");
        assertTrue(nextWindow.allowed());
        assertEquals(29L, nextWindow.remaining());
        assertEquals(0L, nextWindow.retryAfterSeconds());
        assertEquals(2, redisTemplate.expireCalls.size());
    }

    @Test
    void failsOpenWhenRedisThrowsOrReturnsNull() {
        RecordingRedisTemplate redisTemplate = new RecordingRedisTemplate();
        redisTemplate.throwOnIncrement.set(true);
        RedisRateLimiterService service = new RedisRateLimiterService(
                redisTemplate,
                Clock.fixed(Instant.ofEpochSecond(1_700_000_000L), ZoneOffset.UTC)
        );

        RateLimitDecision onException = service.checkAllowed(RateLimitTier.ADMIN, "acct:admin");
        assertTrue(onException.allowed());
        assertEquals(60, onException.limit());
        assertEquals(60L, onException.remaining());
        assertEquals(0L, onException.retryAfterSeconds());

        redisTemplate.throwOnIncrement.set(false);
        redisTemplate.returnNullOnIncrement.set(true);
        RateLimitDecision onNull = service.checkAllowed(RateLimitTier.STANDARD, "ip:127.0.0.1");
        assertTrue(onNull.allowed());
        assertEquals(120, onNull.limit());
        assertEquals(120L, onNull.remaining());
        assertEquals(0L, onNull.retryAfterSeconds());
    }

    @Test
    void rejectsNullTierOrBlankIdentity() {
        RecordingRedisTemplate redisTemplate = new RecordingRedisTemplate();
        RedisRateLimiterService service = new RedisRateLimiterService(redisTemplate);

        assertThrows(IllegalArgumentException.class, () -> service.checkAllowed(null, "ip:127.0.0.1"));
        assertThrows(IllegalArgumentException.class, () -> service.checkAllowed(RateLimitTier.STANDARD, null));
        assertThrows(IllegalArgumentException.class, () -> service.checkAllowed(RateLimitTier.STANDARD, "   "));
    }

    private record ExpireCall(String key, Duration duration) {
    }

    private static final class RecordingRedisTemplate extends StringRedisTemplate {
        private final Map<String, AtomicLong> counters = new ConcurrentHashMap<>();
        private final List<ExpireCall> expireCalls = new ArrayList<>();
        private final AtomicBoolean throwOnIncrement = new AtomicBoolean(false);
        private final AtomicBoolean returnNullOnIncrement = new AtomicBoolean(false);
        private final ValueOperations<String, String> valueOps;

        RecordingRedisTemplate() {
            super(stubFactory());
            this.valueOps = createValueOps();
        }

        @Override
        public ValueOperations<String, String> opsForValue() {
            return valueOps;
        }

        @Override
        public Boolean expire(String key, Duration timeout) {
            expireCalls.add(new ExpireCall(key, timeout));
            return Boolean.TRUE;
        }

        @SuppressWarnings("unchecked")
        private ValueOperations<String, String> createValueOps() {
            return (ValueOperations<String, String>) Proxy.newProxyInstance(
                    ValueOperations.class.getClassLoader(),
                    new Class<?>[]{ValueOperations.class},
                    (proxy, method, args) -> {
                        if ("increment".equals(method.getName()) && args != null && args.length == 1) {
                            if (throwOnIncrement.get()) {
                                throw new IllegalStateException("Redis connection refused");
                            }
                            if (returnNullOnIncrement.get()) {
                                return null;
                            }
                            String key = String.valueOf(args[0]);
                            return counters.computeIfAbsent(key, ignored -> new AtomicLong()).incrementAndGet();
                        }
                        return null;
                    }
            );
        }

        private static RedisConnectionFactory stubFactory() {
            return (RedisConnectionFactory) Proxy.newProxyInstance(
                    RedisConnectionFactory.class.getClassLoader(),
                    new Class<?>[]{RedisConnectionFactory.class},
                    (proxy, method, args) -> null
            );
        }
    }

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> current;

        MutableClock(Instant initial) {
            this.current = new AtomicReference<>(initial);
        }

        void setInstant(Instant instant) {
            this.current.set(instant);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }
}

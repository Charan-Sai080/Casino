package com.casino.core.observability;

import com.casino.core.event.OutboxEventRepository;
import com.casino.core.event.worker.DeadLetterEventRepository;
import com.casino.core.ws.WebSocketPresenceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.Ordered;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;

import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RateLimitFilterTest {

    private InMemoryRedisTemplate redisTemplate;
    private CasinoMetricsRegistry metricsRegistry;
    private RateLimitFilter filter;

    @BeforeEach
    void setUp() {
        redisTemplate = new InMemoryRedisTemplate();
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
        metricsRegistry = new CasinoMetricsRegistry(new WebSocketPresenceService(), outboxRepo, dlqRepo);
        RedisRateLimiterService limiterService = new RedisRateLimiterService(
                redisTemplate,
                Clock.fixed(Instant.ofEpochSecond(1_700_000_020L), ZoneOffset.UTC)
        );
        filter = new RateLimitFilter(limiterService, metricsRegistry);
    }

    @Test
    void orderIsHighestPrecedencePlusThirty() {
        assertEquals(Ordered.HIGHEST_PRECEDENCE + 30, filter.getOrder());
    }

    @Test
    void classifiesEndpointsIntoCorrectTiers() {
        assertEquals(RateLimitTier.GAMEPLAY_WRITE, RateLimitFilter.classifyTier("POST", "/api/wallet/deposit"));
        assertEquals(RateLimitTier.GAMEPLAY_WRITE, RateLimitFilter.classifyTier("POST", "/api/games/dice/bet"));
        assertEquals(RateLimitTier.GAMEPLAY_WRITE, RateLimitFilter.classifyTier("POST", "/api/games/blackjack/rounds"));

        assertEquals(RateLimitTier.STANDARD, RateLimitFilter.classifyTier("GET", "/api/wallet/balance"));
        assertEquals(RateLimitTier.STANDARD, RateLimitFilter.classifyTier("GET", "/api/stats"));
        assertEquals(RateLimitTier.STANDARD, RateLimitFilter.classifyTier("POST", "/api/sessions"));

        assertEquals(RateLimitTier.ADMIN, RateLimitFilter.classifyTier("GET", "/api/admin/overview"));
        assertEquals(RateLimitTier.ADMIN, RateLimitFilter.classifyTier("POST", "/api/admin/outbox/retry-failed"));
    }

    @Test
    void resolvesSessionAccountIdBeforeForwardedIpAndSanitizesIp() {
        UUID accountId = UUID.randomUUID();
        MockHttpServletRequest authedRequest = new MockHttpServletRequest("POST", "/api/games/dice/bet");
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("account_id", accountId.toString());
        authedRequest.setSession(session);
        authedRequest.addHeader("X-Forwarded-For", "203.0.113.10, 10.0.0.1");
        assertEquals("acct:" + accountId, RateLimitFilter.resolveIdentity(authedRequest));

        MockHttpServletRequest xffRequest = new MockHttpServletRequest("GET", "/api/stats");
        xffRequest.addHeader("X-Forwarded-For", " 198.51.100.42\r\n, 10.0.0.2 ");
        assertEquals("ip:198.51.100.42", RateLimitFilter.resolveIdentity(xffRequest));

        MockHttpServletRequest remoteAddrRequest = new MockHttpServletRequest("GET", "/api/stats");
        remoteAddrRequest.setRemoteAddr("192.0.2.55");
        assertEquals("ip:192.0.2.55", RateLimitFilter.resolveIdentity(remoteAddrRequest));
    }

    @Test
    void enforces429WithHeadersAndIncrementsMetrics() throws Exception {
        UUID accountId = UUID.randomUUID();
        AtomicInteger chainCalls = new AtomicInteger();

        for (int i = 0; i < RateLimitTier.GAMEPLAY_WRITE.maxRequestsPerWindow(); i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/games/dice/bet");
            MockHttpSession session = new MockHttpSession();
            session.setAttribute("account_id", accountId.toString());
            req.setSession(session);
            MockHttpServletResponse res = new MockHttpServletResponse();

            filter.doFilter(req, res, (request, response) -> chainCalls.incrementAndGet());
            assertEquals(200, res.getStatus());
            assertEquals("30", res.getHeader("X-RateLimit-Limit"));
            assertEquals(String.valueOf(29 - i), res.getHeader("X-RateLimit-Remaining"));
        }

        MockHttpServletRequest blockedReq = new MockHttpServletRequest("POST", "/api/games/dice/bet");
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("account_id", accountId.toString());
        blockedReq.setSession(session);
        MockHttpServletResponse blockedRes = new MockHttpServletResponse();

        filter.doFilter(blockedReq, blockedRes, (request, response) -> chainCalls.incrementAndGet());

        assertEquals(RateLimitTier.GAMEPLAY_WRITE.maxRequestsPerWindow(), chainCalls.get());
        assertEquals(429, blockedRes.getStatus());
        assertEquals("application/json", blockedRes.getContentType());
        assertEquals("30", blockedRes.getHeader("X-RateLimit-Limit"));
        assertEquals("0", blockedRes.getHeader("X-RateLimit-Remaining"));
        assertEquals(String.valueOf(60L - (1_700_000_020L % 60L)), blockedRes.getHeader("Retry-After"));
        assertEquals("{\"error\":\"Rate limit exceeded. Please retry later.\"}", blockedRes.getContentAsString());
        assertEquals(1L, metricsRegistry.getTotalRateLimitRejections());
        assertTrue(metricsRegistry.renderPrometheusText()
                .contains("casino_rate_limit_rejected_total{tier=\"GAMEPLAY_WRITE\"} 1"));
    }

    @Test
    void bypassesMetricsAndNonApiPaths() throws Exception {
        String[] bypassedUris = {
                "/api/metrics/prometheus",
                "/api/metrics",
                "/admin.html",
                "/ws/casino",
                "/index.html"
        };

        AtomicInteger chainCalls = new AtomicInteger();
        for (String uri : bypassedUris) {
            MockHttpServletRequest req = new MockHttpServletRequest("GET", uri);
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req, res, (request, response) -> chainCalls.incrementAndGet());
            assertNull(res.getHeader("X-RateLimit-Limit"), "Expected no rate limit header for " + uri);
            assertNull(res.getHeader("X-RateLimit-Remaining"), "Expected no remaining header for " + uri);
        }

        assertEquals(bypassedUris.length, chainCalls.get());
        assertTrue(redisTemplate.counters.isEmpty());
    }

    @Test
    void failsOpenWhenRedisThrowsException() throws Exception {
        redisTemplate.failOnIncrement.set(true);
        AtomicInteger chainCalls = new AtomicInteger();

        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/wallet/deposit");
        req.setRemoteAddr("10.1.2.3");
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilter(req, res, (request, response) -> chainCalls.incrementAndGet());

        assertEquals(1, chainCalls.get());
        assertEquals(200, res.getStatus());
        assertEquals("30", res.getHeader("X-RateLimit-Limit"));
        assertEquals("30", res.getHeader("X-RateLimit-Remaining"));
        assertEquals(0L, metricsRegistry.getTotalRateLimitRejections());
    }

    private static final class InMemoryRedisTemplate extends StringRedisTemplate {
        private final Map<String, AtomicLong> counters = new ConcurrentHashMap<>();
        private final AtomicBoolean failOnIncrement = new AtomicBoolean(false);
        private final ValueOperations<String, String> valueOps;

        InMemoryRedisTemplate() {
            super(stubFactory());
            this.valueOps = createValueOps();
        }

        @Override
        public ValueOperations<String, String> opsForValue() {
            return valueOps;
        }

        @Override
        public Boolean expire(String key, Duration timeout) {
            return Boolean.TRUE;
        }

        @SuppressWarnings("unchecked")
        private ValueOperations<String, String> createValueOps() {
            return (ValueOperations<String, String>) Proxy.newProxyInstance(
                    ValueOperations.class.getClassLoader(),
                    new Class<?>[]{ValueOperations.class},
                    (proxy, method, args) -> {
                        if ("increment".equals(method.getName()) && args != null && args.length == 1) {
                            if (failOnIncrement.get()) {
                                throw new IllegalStateException("Redis unavailable");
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
}

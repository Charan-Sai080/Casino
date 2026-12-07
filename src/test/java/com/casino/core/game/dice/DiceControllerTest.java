package com.casino.core.game.dice;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.casino.core.exception.GlobalExceptionHandler;
import com.casino.core.exception.InsufficientFundsException;
import com.casino.core.game.dice.dto.DiceBetHistoryItem;
import com.casino.core.game.dice.dto.DiceBetRequest;
import com.casino.core.game.dice.dto.DiceBetResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class DiceControllerTest {

    private MockMvc mockMvc;
    private StubDiceGameEngine diceGameEngine;
    private InMemoryStringRedisTemplate redisTemplate;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        diceGameEngine = new StubDiceGameEngine();
        redisTemplate = new InMemoryStringRedisTemplate();
        objectMapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        DiceController controller = new DiceController(diceGameEngine, redisTemplate, objectMapper);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper))
                .build();
    }

    @Test
    void playBetReturns401WithoutSessionOrInvalidUuidWithoutTouchingRedis() throws Exception {
        String body = "{\"betAmount\":10.00,\"target\":50.00,\"condition\":\"UNDER\"}";

        mockMvc.perform(post("/api/games/dice/bet")
                        .header("Idempotency-Key", "k1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/games/dice/bet")
                        .sessionAttr("account_id", "  ")
                        .header("Idempotency-Key", "k1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/games/dice/bet")
                        .sessionAttr("account_id", "invalid-uuid")
                        .header("Idempotency-Key", "k1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());

        assertEquals(0, redisTemplate.redisOpsCount.get());
        assertEquals(0, diceGameEngine.playCalls.get());
    }

    @Test
    void playBetReturns400ForMissingBlankOrTooLongIdempotencyKey() throws Exception {
        UUID accountId = UUID.randomUUID();
        String body = "{\"betAmount\":10.00,\"target\":50.00,\"condition\":\"UNDER\"}";

        mockMvc.perform(post("/api/games/dice/bet")
                        .sessionAttr("account_id", accountId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/games/dice/bet")
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "   ")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/games/dice/bet")
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "a".repeat(129))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());

        assertEquals(0, redisTemplate.redisOpsCount.get());
        assertEquals(0, diceGameEngine.playCalls.get());
    }

    @Test
    void playBetReturns400ForInvalidTargetOrBetAmount() throws Exception {
        UUID accountId = UUID.randomUUID();

        mockMvc.perform(post("/api/games/dice/bet")
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "bad-target-low")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"betAmount\":10.00,\"target\":0.50,\"condition\":\"UNDER\"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/games/dice/bet")
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "bad-target-high")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"betAmount\":10.00,\"target\":99.00,\"condition\":\"OVER\"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/games/dice/bet")
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "bad-amount")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"betAmount\":-5.00,\"target\":50.00,\"condition\":\"UNDER\"}"))
                .andExpect(status().isBadRequest());

        assertEquals(0, diceGameEngine.playCalls.get());
    }

    @Test
    void playBetReturns400OnInsufficientFundsAndReleasesRedisLock() throws Exception {
        UUID accountId = UUID.randomUUID();
        diceGameEngine.exceptionToThrow = new InsufficientFundsException("Insufficient funds");

        mockMvc.perform(post("/api/games/dice/bet")
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "broke-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"betAmount\":500.00,\"target\":50.00,\"condition\":\"UNDER\"}"))
                .andExpect(status().isBadRequest());

        assertEquals(1, diceGameEngine.playCalls.get());
        assertFalse(redisTemplate.store.containsKey("lock:dice:" + accountId + ":broke-key"));
        assertFalse(redisTemplate.store.containsKey("idempotency:dice:" + accountId + ":broke-key"));
    }

    @Test
    void playBetExecutesEngineCachesJsonAndReleasesLock() throws Exception {
        UUID accountId = UUID.randomUUID();
        UUID betId = UUID.randomUUID();
        DiceBetResponse expected = sampleResponse(betId);
        diceGameEngine.nextResponse = expected;

        mockMvc.perform(post("/api/games/dice/bet")
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "  bet-key-1  ")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"betAmount\":50.00,\"target\":50.00,\"condition\":\"UNDER\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.betId").value(betId.toString()))
                .andExpect(jsonPath("$.won").value(true))
                .andExpect(jsonPath("$.payout").value(99.0));

        assertEquals(1, diceGameEngine.playCalls.get());
        assertEquals("bet-key-1", diceGameEngine.lastIdempotencyKey);
        assertFalse(redisTemplate.store.containsKey("lock:dice:" + accountId + ":bet-key-1"));
        String cachedJson = redisTemplate.store.get("idempotency:dice:" + accountId + ":bet-key-1");
        assertTrue(cachedJson != null && cachedJson.contains(betId.toString()));
    }

    @Test
    void playBetReplaysCachedResponseWithoutCallingEngineTwice() throws Exception {
        UUID accountId = UUID.randomUUID();
        UUID betId = UUID.randomUUID();
        DiceBetResponse cached = sampleResponse(betId);
        redisTemplate.store.put(
                "idempotency:dice:" + accountId + ":replay-key",
                objectMapper.writeValueAsString(cached)
        );

        mockMvc.perform(post("/api/games/dice/bet")
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "replay-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"betAmount\":50.00,\"target\":50.00,\"condition\":\"UNDER\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.betId").value(betId.toString()))
                .andExpect(jsonPath("$.rollResult").value(23.41));

        assertEquals(0, diceGameEngine.playCalls.get());
    }

    @Test
    void playBetLogsAndFallsThroughToEngineWhenCachedJsonIsCorrupt() throws Exception {
        UUID accountId = UUID.randomUUID();
        UUID betId = UUID.randomUUID();
        String idempKey = "idempotency:dice:" + accountId + ":corrupt-key";
        redisTemplate.store.put(idempKey, "{corrupt-json");
        diceGameEngine.nextResponse = sampleResponse(betId);

        Logger diceLogger = (Logger) LoggerFactory.getLogger(DiceController.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        diceLogger.addAppender(appender);

        try {
            mockMvc.perform(post("/api/games/dice/bet")
                            .sessionAttr("account_id", accountId.toString())
                            .header("Idempotency-Key", "corrupt-key")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"betAmount\":50.00,\"target\":50.00,\"condition\":\"UNDER\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.betId").value(betId.toString()))
                    .andExpect(jsonPath("$.rollResult").value(23.41));

            assertEquals(1, diceGameEngine.playCalls.get());
            assertTrue(appender.list.stream().anyMatch(event ->
                    event.getLevel() == Level.WARN
                            && event.getFormattedMessage().contains("Failed to deserialize cached Dice response")
                            && event.getFormattedMessage().contains(idempKey)
            ));
            assertFalse(redisTemplate.store.containsKey("lock:dice:" + accountId + ":corrupt-key"));
            String updatedCache = redisTemplate.store.get(idempKey);
            assertTrue(updatedCache != null && updatedCache.contains(betId.toString()));
        } finally {
            diceLogger.detachAppender(appender);
        }
    }

    @Test
    void playBetReturns409OnConcurrentLockConflict() throws Exception {
        UUID accountId = UUID.randomUUID();
        redisTemplate.store.put("lock:dice:" + accountId + ":in-flight", "PENDING");

        mockMvc.perform(post("/api/games/dice/bet")
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "in-flight")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"betAmount\":50.00,\"target\":50.00,\"condition\":\"UNDER\"}"))
                .andExpect(status().isConflict());

        assertEquals(0, diceGameEngine.playCalls.get());
    }

    @Test
    void playBetSucceedsInDegradedModeWhenRedisThrows() throws Exception {
        UUID accountId = UUID.randomUUID();
        UUID betId = UUID.randomUUID();
        diceGameEngine.nextResponse = sampleResponse(betId);
        redisTemplate.failAllOperations = true;

        mockMvc.perform(post("/api/games/dice/bet")
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "redis-down-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"betAmount\":50.00,\"target\":50.00,\"condition\":\"UNDER\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.betId").value(betId.toString()));

        assertEquals(1, diceGameEngine.playCalls.get());
    }

    @Test
    void getHistoryValidatesSessionPaginationAndReturnsResults() throws Exception {
        mockMvc.perform(get("/api/games/dice/history"))
                .andExpect(status().isUnauthorized());

        UUID accountId = UUID.randomUUID();
        UUID betId = UUID.randomUUID();
        DiceBetHistoryItem item = new DiceBetHistoryItem(
                betId,
                new BigDecimal("25.0000"),
                new BigDecimal("50.00"),
                DiceCondition.UNDER,
                new BigDecimal("50.00"),
                new BigDecimal("1.9800"),
                new BigDecimal("12.34"),
                true,
                new BigDecimal("49.5000"),
                "hash-1",
                "client-1",
                0L,
                Instant.parse("2026-12-06T16:01:00Z")
        );
        diceGameEngine.nextHistoryPage = new PageImpl<>(List.of(item), PageRequest.of(1, 10), 1);

        mockMvc.perform(get("/api/games/dice/history")
                        .sessionAttr("account_id", accountId.toString())
                        .param("page", "1")
                        .param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].betId").value(betId.toString()))
                .andExpect(jsonPath("$.content[0].won").value(true));

        assertEquals(accountId, diceGameEngine.lastHistoryAccountId);
        assertEquals(1, diceGameEngine.lastPageable.getPageNumber());
        assertEquals(10, diceGameEngine.lastPageable.getPageSize());

        mockMvc.perform(get("/api/games/dice/history")
                        .sessionAttr("account_id", accountId.toString())
                        .param("page", "-1"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/games/dice/history")
                        .sessionAttr("account_id", accountId.toString())
                        .param("size", "0"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/games/dice/history")
                        .sessionAttr("account_id", accountId.toString())
                        .param("size", "101"))
                .andExpect(status().isBadRequest());
    }

    private static DiceBetResponse sampleResponse(UUID betId) {
        return new DiceBetResponse(
                betId,
                new BigDecimal("50.0000"),
                new BigDecimal("50.00"),
                DiceCondition.UNDER,
                new BigDecimal("50.00"),
                new BigDecimal("1.9800"),
                new BigDecimal("23.41"),
                true,
                new BigDecimal("99.0000"),
                new BigDecimal("10049.0000"),
                "a".repeat(64),
                "player-seed",
                0L,
                Instant.parse("2026-12-06T16:01:00Z")
        );
    }

    private static class StubDiceGameEngine extends DiceGameEngine {
        private DiceBetResponse nextResponse;
        private RuntimeException exceptionToThrow;
        private Page<DiceBetHistoryItem> nextHistoryPage = Page.empty();
        private final AtomicInteger playCalls = new AtomicInteger(0);
        private String lastIdempotencyKey;
        private UUID lastHistoryAccountId;
        private Pageable lastPageable;

        StubDiceGameEngine() {
            super(null, null, null, null, null, null, null, null);
        }

        @Override
        public DiceBetResponse play(UUID accountId, DiceBetRequest request, String idempotencyKey) {
            playCalls.incrementAndGet();
            this.lastIdempotencyKey = idempotencyKey;
            if (exceptionToThrow != null) {
                throw exceptionToThrow;
            }
            return nextResponse;
        }

        @Override
        public Page<DiceBetHistoryItem> getHistory(UUID accountId, Pageable pageable) {
            this.lastHistoryAccountId = accountId;
            this.lastPageable = pageable;
            return nextHistoryPage;
        }
    }

    private static class InMemoryStringRedisTemplate extends StringRedisTemplate {
        private final Map<String, String> store = new ConcurrentHashMap<>();
        private final AtomicInteger redisOpsCount = new AtomicInteger(0);
        private boolean failAllOperations = false;

        @SuppressWarnings("unchecked")
        private final ValueOperations<String, String> valueOps = (ValueOperations<String, String>) Proxy.newProxyInstance(
                ValueOperations.class.getClassLoader(),
                new Class<?>[]{ValueOperations.class},
                (proxy, method, args) -> {
                    redisOpsCount.incrementAndGet();
                    if (failAllOperations) {
                        throw new RuntimeException("Simulated Redis outage");
                    }
                    return switch (method.getName()) {
                        case "get" -> store.get(String.valueOf(args[0]));
                        case "set" -> {
                            store.put(String.valueOf(args[0]), String.valueOf(args[1]));
                            yield null;
                        }
                        case "setIfAbsent" -> store.putIfAbsent(String.valueOf(args[0]), String.valueOf(args[1])) == null;
                        default -> throw new UnsupportedOperationException("Unexpected ValueOperations call: " + method.getName());
                    };
                }
        );

        @Override
        public ValueOperations<String, String> opsForValue() {
            return valueOps;
        }

        @Override
        public Boolean delete(String key) {
            redisOpsCount.incrementAndGet();
            if (failAllOperations) {
                throw new RuntimeException("Simulated Redis outage");
            }
            return store.remove(key) != null;
        }
    }
}

package com.casino.core.game.blackjack;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.casino.core.exception.GlobalExceptionHandler;
import com.casino.core.exception.InsufficientFundsException;
import com.casino.core.game.blackjack.dto.BlackjackActionRequest;
import com.casino.core.game.blackjack.dto.BlackjackRoundView;
import com.casino.core.game.blackjack.dto.StartBlackjackRequest;
import com.casino.core.game.blackjack.dto.StompBlackjackActionMessage;
import com.casino.core.game.card.Card;
import com.casino.core.game.card.CardView;
import com.casino.core.ws.GameEventPublisher;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.core.MethodParameter;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.MediaType;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.messaging.handler.annotation.support.MethodArgumentNotValidException;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.support.GenericMessage;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.security.Principal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class BlackjackControllerTest {

    private MockMvc mockMvc;
    private StubBlackjackGameEngine blackjackGameEngine;
    private RecordingGameEventPublisher gameEventPublisher;
    private InMemoryStringRedisTemplate redisTemplate;
    private ObjectMapper objectMapper;
    private BlackjackController controller;

    @BeforeEach
    void setUp() {
        blackjackGameEngine = new StubBlackjackGameEngine();
        gameEventPublisher = new RecordingGameEventPublisher();
        redisTemplate = new InMemoryStringRedisTemplate();
        objectMapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        controller = new BlackjackController(
                blackjackGameEngine,
                gameEventPublisher,
                redisTemplate,
                objectMapper
        );
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(
                        new StringHttpMessageConverter(),
                        new MappingJackson2HttpMessageConverter(objectMapper)
                )
                .build();
    }

    @Test
    void startRoundReturns401WithoutSessionOrInvalidUuidWithoutTouchingRedis() throws Exception {
        String body = "{\"betAmount\":25.00}";

        mockMvc.perform(post("/api/games/blackjack/rounds")
                        .header("Idempotency-Key", "start-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/games/blackjack/rounds")
                        .sessionAttr("account_id", "   ")
                        .header("Idempotency-Key", "start-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/games/blackjack/rounds")
                        .sessionAttr("account_id", "not-a-uuid")
                        .header("Idempotency-Key", "start-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());

        assertEquals(0, redisTemplate.redisOpsCount.get());
        assertEquals(0, blackjackGameEngine.startCalls.get());
        assertTrue(gameEventPublisher.deliveries.isEmpty());
    }

    @Test
    void startRoundReturns400ForInvalidIdempotencyKeyOrBetAmountWithoutTouchingRedis() throws Exception {
        UUID accountId = UUID.randomUUID();
        String validBody = "{\"betAmount\":25.00}";

        mockMvc.perform(post("/api/games/blackjack/rounds")
                        .sessionAttr("account_id", accountId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBody))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/games/blackjack/rounds")
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "   ")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBody))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/games/blackjack/rounds")
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "k".repeat(129))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBody))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/games/blackjack/rounds")
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "bad-bet")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"betAmount\":-10.00}"))
                .andExpect(status().isBadRequest());

        assertEquals(0, redisTemplate.redisOpsCount.get());
        assertEquals(0, blackjackGameEngine.startCalls.get());
    }

    @Test
    void startRoundReturns409OnActiveRoundConflictAndReleasesRedisLock() throws Exception {
        UUID accountId = UUID.randomUUID();
        blackjackGameEngine.startException = new IllegalStateException("Finish active Blackjack round before starting a new one");

        mockMvc.perform(post("/api/games/blackjack/rounds")
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "active-conflict")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"betAmount\":50.00}"))
                .andExpect(status().isConflict())
                .andExpect(content().string("Finish active Blackjack round before starting a new one"));

        assertEquals(1, blackjackGameEngine.startCalls.get());
        assertFalse(redisTemplate.store.containsKey("lock:blackjack:start:" + accountId + ":active-conflict"));
        assertFalse(redisTemplate.store.containsKey("idempotency:blackjack:start:" + accountId + ":active-conflict"));
        assertTrue(gameEventPublisher.deliveries.isEmpty());
    }

    @Test
    void startRoundReturns409OnConcurrentRedisLockConflict() throws Exception {
        UUID accountId = UUID.randomUUID();
        redisTemplate.store.put("lock:blackjack:start:" + accountId + ":in-flight", "PENDING");

        mockMvc.perform(post("/api/games/blackjack/rounds")
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "in-flight")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"betAmount\":50.00}"))
                .andExpect(status().isConflict());

        assertEquals(0, blackjackGameEngine.startCalls.get());
        assertTrue(gameEventPublisher.deliveries.isEmpty());
    }

    @Test
    void startRoundExecutesEngineCachesJsonReleasesLockAndPublishesWsView() throws Exception {
        UUID accountId = UUID.randomUUID();
        UUID roundId = UUID.randomUUID();
        BlackjackRoundView expected = activeRoundView(roundId);
        blackjackGameEngine.nextStartView = expected;

        mockMvc.perform(post("/api/games/blackjack/rounds")
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "  start-key-1  ")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"betAmount\":50.00}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roundId").value(roundId.toString()))
                .andExpect(jsonPath("$.state").value("PLAYER_TURN"))
                .andExpect(jsonPath("$.dealerCards[1].hidden").value(true))
                .andExpect(jsonPath("$.dealerCards[1].code").value("??"));

        assertEquals(1, blackjackGameEngine.startCalls.get());
        assertEquals("start-key-1", blackjackGameEngine.lastIdempotencyKey);
        assertFalse(redisTemplate.store.containsKey("lock:blackjack:start:" + accountId + ":start-key-1"));
        String cachedJson = redisTemplate.store.get("idempotency:blackjack:start:" + accountId + ":start-key-1");
        assertTrue(cachedJson != null && cachedJson.contains(roundId.toString()));

        assertEquals(1, gameEventPublisher.deliveries.size());
        RecordedDelivery delivery = gameEventPublisher.deliveries.get(0);
        assertEquals(accountId, delivery.accountId());
        assertEquals("/queue/blackjack", delivery.destination());
        assertEquals(expected, delivery.payload());
    }

    @Test
    void startRoundStillReturns200WhenWebSocketPublishFails() throws Exception {
        UUID accountId = UUID.randomUUID();
        UUID roundId = UUID.randomUUID();
        blackjackGameEngine.nextStartView = activeRoundView(roundId);
        gameEventPublisher.throwOnSend = true;

        mockMvc.perform(post("/api/games/blackjack/rounds")
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "ws-fail-ok")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"betAmount\":50.00}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roundId").value(roundId.toString()));

        assertEquals(1, blackjackGameEngine.startCalls.get());
        assertFalse(redisTemplate.store.containsKey("lock:blackjack:start:" + accountId + ":ws-fail-ok"));
    }

    @Test
    void startRoundReplaysCachedResponseWithoutCallingEngineTwice() throws Exception {
        UUID accountId = UUID.randomUUID();
        UUID roundId = UUID.randomUUID();
        BlackjackRoundView cached = activeRoundView(roundId);
        redisTemplate.store.put(
                "idempotency:blackjack:start:" + accountId + ":replay-start",
                objectMapper.writeValueAsString(cached)
        );

        mockMvc.perform(post("/api/games/blackjack/rounds")
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "replay-start")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"betAmount\":50.00}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roundId").value(roundId.toString()))
                .andExpect(jsonPath("$.playerScore").value(19));

        assertEquals(0, blackjackGameEngine.startCalls.get());
        assertTrue(gameEventPublisher.deliveries.isEmpty());
    }

    @Test
    void startRoundFallsThroughToEngineWhenCachedJsonIsCorruptAndLogsWarning() throws Exception {
        UUID accountId = UUID.randomUUID();
        UUID roundId = UUID.randomUUID();
        String idempKey = "idempotency:blackjack:start:" + accountId + ":corrupt-start";
        redisTemplate.store.put(idempKey, "{corrupt-json");
        blackjackGameEngine.nextStartView = activeRoundView(roundId);

        Logger controllerLogger = (Logger) LoggerFactory.getLogger(BlackjackController.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        controllerLogger.addAppender(appender);

        try {
            mockMvc.perform(post("/api/games/blackjack/rounds")
                            .sessionAttr("account_id", accountId.toString())
                            .header("Idempotency-Key", "corrupt-start")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"betAmount\":50.00}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.roundId").value(roundId.toString()));

            assertEquals(1, blackjackGameEngine.startCalls.get());
            assertTrue(appender.list.stream().anyMatch(event ->
                    event.getLevel() == Level.WARN
                            && event.getFormattedMessage().contains("Failed to deserialize cached Blackjack response")
                            && event.getFormattedMessage().contains(idempKey)
            ));
            assertFalse(redisTemplate.store.containsKey("lock:blackjack:start:" + accountId + ":corrupt-start"));
            assertEquals(1, gameEventPublisher.deliveries.size());
        } finally {
            controllerLogger.detachAppender(appender);
        }
    }

    @Test
    void startRoundSucceedsInDegradedModeWhenRedisThrows() throws Exception {
        UUID accountId = UUID.randomUUID();
        UUID roundId = UUID.randomUUID();
        blackjackGameEngine.nextStartView = activeRoundView(roundId);
        redisTemplate.failAllOperations = true;

        mockMvc.perform(post("/api/games/blackjack/rounds")
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "redis-down")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"betAmount\":50.00}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roundId").value(roundId.toString()));

        assertEquals(1, blackjackGameEngine.startCalls.get());
        assertEquals(1, gameEventPublisher.deliveries.size());
    }

    @Test
    void performActionHandlesAuthValidationExecutionReplayAndConflicts() throws Exception {
        UUID accountId = UUID.randomUUID();
        UUID roundId = UUID.randomUUID();

        // 401 unauthenticated without touching Redis
        mockMvc.perform(post("/api/games/blackjack/rounds/{roundId}/actions", roundId)
                        .header("Idempotency-Key", "act-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"HIT\"}"))
                .andExpect(status().isUnauthorized());
        assertEquals(0, redisTemplate.redisOpsCount.get());

        // 400 missing/blank Idempotency-Key and null action
        mockMvc.perform(post("/api/games/blackjack/rounds/{roundId}/actions", roundId)
                        .sessionAttr("account_id", accountId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"HIT\"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/games/blackjack/rounds/{roundId}/actions", roundId)
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "   ")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"HIT\"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/games/blackjack/rounds/{roundId}/actions", roundId)
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "act-null")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());
        assertEquals(0, blackjackGameEngine.actionCalls.get());

        // 200 valid STAND / DOUBLE_DOWN execution + cache + WS push
        BlackjackRoundView completed = completedRoundView(roundId, BlackjackOutcome.PLAYER_WIN, true);
        blackjackGameEngine.nextActionView = completed;

        mockMvc.perform(post("/api/games/blackjack/rounds/{roundId}/actions", roundId)
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "act-dd-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"DOUBLE_DOWN\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roundId").value(roundId.toString()))
                .andExpect(jsonPath("$.state").value("COMPLETED"))
                .andExpect(jsonPath("$.outcome").value("PLAYER_WIN"))
                .andExpect(jsonPath("$.doubled").value(true));

        assertEquals(1, blackjackGameEngine.actionCalls.get());
        assertEquals(roundId, blackjackGameEngine.lastRoundId);
        assertEquals(BlackjackAction.DOUBLE_DOWN, blackjackGameEngine.lastActionRequest.action());
        assertFalse(redisTemplate.store.containsKey("lock:blackjack:action:" + accountId + ":" + roundId + ":act-dd-1"));
        assertTrue(redisTemplate.store.containsKey("idempotency:blackjack:action:" + accountId + ":" + roundId + ":act-dd-1"));
        assertEquals(1, gameEventPublisher.deliveries.size());
        assertEquals("/queue/blackjack", gameEventPublisher.deliveries.get(0).destination());

        // 200 idempotency replay without invoking engine again
        mockMvc.perform(post("/api/games/blackjack/rounds/{roundId}/actions", roundId)
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "act-dd-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"DOUBLE_DOWN\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("PLAYER_WIN"));
        assertEquals(1, blackjackGameEngine.actionCalls.get());

        // 409 concurrent Redis lock
        redisTemplate.store.put("lock:blackjack:action:" + accountId + ":" + roundId + ":act-busy", "PENDING");
        mockMvc.perform(post("/api/games/blackjack/rounds/{roundId}/actions", roundId)
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "act-busy")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"HIT\"}"))
                .andExpect(status().isConflict());
        assertEquals(1, blackjackGameEngine.actionCalls.get());

        // 409 IllegalStateException from engine releases lock
        blackjackGameEngine.actionException = new IllegalStateException("Round is not in PLAYER_TURN state");
        mockMvc.perform(post("/api/games/blackjack/rounds/{roundId}/actions", roundId)
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "act-completed")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"HIT\"}"))
                .andExpect(status().isConflict())
                .andExpect(content().string("Round is not in PLAYER_TURN state"));
        assertFalse(redisTemplate.store.containsKey("lock:blackjack:action:" + accountId + ":" + roundId + ":act-completed"));
    }

    @Test
    void getActiveRoundReturns401Or204WhenEmptyOr200WhenActive() throws Exception {
        mockMvc.perform(get("/api/games/blackjack/rounds/active"))
                .andExpect(status().isUnauthorized());

        UUID accountId = UUID.randomUUID();
        blackjackGameEngine.nextActiveRound = Optional.empty();
        mockMvc.perform(get("/api/games/blackjack/rounds/active")
                        .sessionAttr("account_id", accountId.toString()))
                .andExpect(status().isNoContent());

        UUID roundId = UUID.randomUUID();
        blackjackGameEngine.nextActiveRound = Optional.of(activeRoundView(roundId));
        mockMvc.perform(get("/api/games/blackjack/rounds/active")
                        .sessionAttr("account_id", accountId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roundId").value(roundId.toString()))
                .andExpect(jsonPath("$.state").value("PLAYER_TURN"));
    }

    @Test
    void getRoundAndHistoryValidateSessionPaginationAndReturnViews() throws Exception {
        UUID accountId = UUID.randomUUID();
        UUID roundId = UUID.randomUUID();

        mockMvc.perform(get("/api/games/blackjack/rounds/{roundId}", roundId))
                .andExpect(status().isUnauthorized());

        blackjackGameEngine.nextGetRoundView = completedRoundView(roundId, BlackjackOutcome.DEALER_BUST, false);
        mockMvc.perform(get("/api/games/blackjack/rounds/{roundId}", roundId)
                        .sessionAttr("account_id", accountId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roundId").value(roundId.toString()))
                .andExpect(jsonPath("$.outcome").value("DEALER_BUST"));

        blackjackGameEngine.getRoundException = new IllegalArgumentException("Blackjack round not found");
        mockMvc.perform(get("/api/games/blackjack/rounds/{roundId}", UUID.randomUUID())
                        .sessionAttr("account_id", accountId.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(content().string("Blackjack round not found"));

        mockMvc.perform(get("/api/games/blackjack/history"))
                .andExpect(status().isUnauthorized());

        BlackjackRoundView historyItem = completedRoundView(roundId, BlackjackOutcome.PLAYER_WIN, false);
        blackjackGameEngine.nextHistoryPage = new PageImpl<>(List.of(historyItem), PageRequest.of(1, 10), 1);
        mockMvc.perform(get("/api/games/blackjack/history")
                        .sessionAttr("account_id", accountId.toString())
                        .param("page", "1")
                        .param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].roundId").value(roundId.toString()))
                .andExpect(jsonPath("$.content[0].outcome").value("PLAYER_WIN"));

        assertEquals(accountId, blackjackGameEngine.lastHistoryAccountId);
        assertEquals(1, blackjackGameEngine.lastPageable.getPageNumber());
        assertEquals(10, blackjackGameEngine.lastPageable.getPageSize());

        mockMvc.perform(get("/api/games/blackjack/history")
                        .sessionAttr("account_id", accountId.toString())
                        .param("page", "-1"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/games/blackjack/history")
                        .sessionAttr("account_id", accountId.toString())
                        .param("size", "0"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/games/blackjack/history")
                        .sessionAttr("account_id", accountId.toString())
                        .param("size", "101"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void stompHandlersRouteStartActionAndSanitizedErrorsToUserQueues() throws Exception {
        UUID accountId = UUID.randomUUID();
        UUID roundId = UUID.randomUUID();
        Principal principal = accountId::toString;

        BlackjackRoundView started = activeRoundView(roundId);
        blackjackGameEngine.nextStartView = started;
        controller.handleStompStart(new StartBlackjackRequest(new BigDecimal("50.00")), "  stomp-start-1  ", principal);

        assertEquals(1, blackjackGameEngine.startCalls.get());
        assertEquals("stomp-start-1", blackjackGameEngine.lastIdempotencyKey);
        assertEquals(1, gameEventPublisher.deliveries.size());
        assertEquals(accountId, gameEventPublisher.deliveries.get(0).accountId());
        assertEquals("/queue/blackjack", gameEventPublisher.deliveries.get(0).destination());
        assertEquals(started, gameEventPublisher.deliveries.get(0).payload());

        BlackjackRoundView acted = completedRoundView(roundId, BlackjackOutcome.PLAYER_WIN, false);
        blackjackGameEngine.nextActionView = acted;
        controller.handleStompAction(
                new StompBlackjackActionMessage(roundId, BlackjackAction.STAND),
                null,
                principal
        );

        assertEquals(1, blackjackGameEngine.actionCalls.get());
        assertNull(blackjackGameEngine.lastIdempotencyKey);
        assertEquals(BlackjackAction.STAND, blackjackGameEngine.lastActionRequest.action());
        assertEquals(2, gameEventPublisher.deliveries.size());
        assertEquals("/queue/blackjack", gameEventPublisher.deliveries.get(1).destination());
        assertEquals(acted, gameEventPublisher.deliveries.get(1).payload());

        // Auth validation
        assertThrows(IllegalStateException.class,
                () -> controller.handleStompStart(new StartBlackjackRequest(new BigDecimal("10.00")), "k", null));
        assertThrows(IllegalStateException.class,
                () -> controller.handleStompAction(new StompBlackjackActionMessage(roundId, BlackjackAction.HIT), "k", () -> "invalid"));

        // Exception handler sends sanitized errors to /queue/errors
        gameEventPublisher.deliveries.clear();
        MethodParameter startParam = new MethodParameter(
                BlackjackController.class.getDeclaredMethod(
                        "handleStompStart",
                        StartBlackjackRequest.class,
                        String.class,
                        Principal.class
                ),
                0
        );
        controller.handleStompException(
                new DataIntegrityViolationException("SQL [insert]; constraint [uq_blackjack_rounds_account_idempotency]"),
                principal
        );
        controller.handleStompException(new IllegalStateException("Round is not in PLAYER_TURN state"), principal);
        controller.handleStompException(new InsufficientFundsException("Insufficient funds"), principal);
        controller.handleStompException(
                new MethodArgumentNotValidException(new GenericMessage<>("{}"), startParam),
                principal
        );
        controller.handleStompException(
                new MessageConversionException("Cannot deserialize field secretInternalDetail"),
                principal
        );
        controller.handleStompException(new RuntimeException("secret internal DB trace"), principal);
        controller.handleStompException(new IllegalStateException("ignored"), null);

        assertEquals(6, gameEventPublisher.deliveries.size());
        assertEquals("/queue/errors", gameEventPublisher.deliveries.get(0).destination());
        assertEquals(
                Map.of("error", "Request violates data integrity or duplicate constraint"),
                gameEventPublisher.deliveries.get(0).payload()
        );
        assertEquals(Map.of("error", "Round is not in PLAYER_TURN state"), gameEventPublisher.deliveries.get(1).payload());
        assertEquals(Map.of("error", "Insufficient funds"), gameEventPublisher.deliveries.get(2).payload());
        assertEquals("/queue/errors", gameEventPublisher.deliveries.get(3).destination());
        assertEquals(Map.of("error", "Invalid Blackjack request payload"), gameEventPublisher.deliveries.get(3).payload());
        assertEquals("/queue/errors", gameEventPublisher.deliveries.get(4).destination());
        assertEquals(Map.of("error", "Invalid Blackjack request payload"), gameEventPublisher.deliveries.get(4).payload());
        assertEquals(
                Map.of("error", "Unexpected error processing Blackjack request"),
                gameEventPublisher.deliveries.get(5).payload()
        );
    }

    @Test
    void handleStompStartRejectsInvalidRequestBetAmountAndIdempotencyKeyBeforeCallingEngine() {
        UUID accountId = UUID.randomUUID();
        Principal principal = accountId::toString;

        assertThrows(IllegalArgumentException.class,
                () -> controller.handleStompStart(null, "k", principal));
        assertThrows(IllegalArgumentException.class,
                () -> controller.handleStompStart(new StartBlackjackRequest(null), "k", principal));
        assertThrows(IllegalArgumentException.class,
                () -> controller.handleStompStart(new StartBlackjackRequest(BigDecimal.ZERO), "k", principal));
        assertThrows(IllegalArgumentException.class,
                () -> controller.handleStompStart(new StartBlackjackRequest(new BigDecimal("-5.00")), "k", principal));
        assertThrows(IllegalArgumentException.class,
                () -> controller.handleStompStart(new StartBlackjackRequest(new BigDecimal("1.12345")), "k", principal));

        IllegalArgumentException tooManyIntegers = assertThrows(
                IllegalArgumentException.class,
                () -> controller.handleStompStart(
                        new StartBlackjackRequest(new BigDecimal("1234567890123456.0000")),
                        "k",
                        principal
                )
        );
        assertEquals("betAmount must have at most 15 integer digits and 4 decimal places", tooManyIntegers.getMessage());

        assertThrows(IllegalArgumentException.class,
                () -> controller.handleStompStart(new StartBlackjackRequest(new BigDecimal("10.00")), "   ", principal));
        assertThrows(IllegalArgumentException.class,
                () -> controller.handleStompStart(new StartBlackjackRequest(new BigDecimal("10.00")), "k".repeat(129), principal));

        assertEquals(0, blackjackGameEngine.startCalls.get());
        assertTrue(gameEventPublisher.deliveries.isEmpty());

        // Boundary valid bet (15 integer digits, 4 decimal places) with omitted Idempotency-Key succeeds
        BlackjackRoundView boundaryView = activeRoundView(UUID.randomUUID());
        blackjackGameEngine.nextStartView = boundaryView;
        controller.handleStompStart(
                new StartBlackjackRequest(new BigDecimal("123456789012345.1234")),
                null,
                principal
        );

        assertEquals(1, blackjackGameEngine.startCalls.get());
        assertNull(blackjackGameEngine.lastIdempotencyKey);
        assertEquals(1, gameEventPublisher.deliveries.size());
        assertEquals(boundaryView, gameEventPublisher.deliveries.get(0).payload());
    }

    @Test
    void handleStompActionRejectsInvalidMessageAndIdempotencyKeyBeforeCallingEngine() {
        UUID accountId = UUID.randomUUID();
        UUID roundId = UUID.randomUUID();
        Principal principal = accountId::toString;

        assertThrows(IllegalArgumentException.class,
                () -> controller.handleStompAction(null, "k", principal));
        assertThrows(IllegalArgumentException.class,
                () -> controller.handleStompAction(new StompBlackjackActionMessage(null, BlackjackAction.HIT), "k", principal));
        assertThrows(IllegalArgumentException.class,
                () -> controller.handleStompAction(new StompBlackjackActionMessage(roundId, null), "k", principal));
        assertThrows(IllegalArgumentException.class,
                () -> controller.handleStompAction(new StompBlackjackActionMessage(roundId, BlackjackAction.HIT), "   ", principal));
        assertThrows(IllegalArgumentException.class,
                () -> controller.handleStompAction(new StompBlackjackActionMessage(roundId, BlackjackAction.HIT), "k".repeat(129), principal));

        assertEquals(0, blackjackGameEngine.actionCalls.get());
        assertTrue(gameEventPublisher.deliveries.isEmpty());
    }

    private static BlackjackRoundView activeRoundView(UUID roundId) {
        return new BlackjackRoundView(
                roundId,
                BlackjackState.PLAYER_TURN,
                null,
                new BigDecimal("50.0000"),
                new BigDecimal("50.0000"),
                new BigDecimal("0.0000"),
                false,
                false,
                false,
                0,
                new BigDecimal("950.0000"),
                List.of(
                        CardView.visible(Card.fromCode("AS")),
                        CardView.visible(Card.fromCode("8D"))
                ),
                19,
                List.of(),
                0,
                List.of(
                        CardView.visible(Card.fromCode("KC")),
                        CardView.hiddenCard()
                ),
                10,
                List.of(),
                true,
                true,
                true,
                false,
                true,
                "a".repeat(64),
                "player-seed",
                0L,
                Instant.parse("2026-12-07T06:00:00Z"),
                null
        );
    }

    private static BlackjackRoundView completedRoundView(UUID roundId, BlackjackOutcome outcome, boolean doubled) {
        BigDecimal totalBet = doubled ? new BigDecimal("100.0000") : new BigDecimal("50.0000");
        BigDecimal payout = doubled ? new BigDecimal("200.0000") : new BigDecimal("100.0000");
        return new BlackjackRoundView(
                roundId,
                BlackjackState.COMPLETED,
                outcome,
                new BigDecimal("50.0000"),
                totalBet,
                payout,
                doubled,
                false,
                false,
                0,
                new BigDecimal("1050.0000"),
                List.of(
                        CardView.visible(Card.fromCode("AS")),
                        CardView.visible(Card.fromCode("9D"))
                ),
                20,
                List.of(),
                0,
                List.of(
                        CardView.visible(Card.fromCode("KC")),
                        CardView.visible(Card.fromCode("8H"))
                ),
                18,
                List.of(doubled ? BlackjackAction.DOUBLE_DOWN : BlackjackAction.STAND),
                false,
                false,
                false,
                false,
                false,
                "a".repeat(64),
                "player-seed",
                0L,
                Instant.parse("2026-12-07T06:00:00Z"),
                Instant.parse("2026-12-07T06:00:05Z")
        );
    }

    private record RecordedDelivery(UUID accountId, String destination, Object payload) {
    }

    private static class RecordingGameEventPublisher extends GameEventPublisher {
        private final List<RecordedDelivery> deliveries = new ArrayList<>();
        private boolean throwOnSend;

        RecordingGameEventPublisher() {
            super(new SimpMessagingTemplate((MessageChannel) (message, timeout) -> true));
        }

        @Override
        public void sendToUser(UUID accountId, String destination, Object payload) {
            if (throwOnSend) {
                throw new RuntimeException("Simulated WebSocket broker failure");
            }
            deliveries.add(new RecordedDelivery(accountId, destination, payload));
        }
    }

    private static class StubBlackjackGameEngine extends BlackjackGameEngine {
        private BlackjackRoundView nextStartView;
        private RuntimeException startException;
        private BlackjackRoundView nextActionView;
        private RuntimeException actionException;
        private Optional<BlackjackRoundView> nextActiveRound = Optional.empty();
        private BlackjackRoundView nextGetRoundView;
        private RuntimeException getRoundException;
        private Page<BlackjackRoundView> nextHistoryPage = Page.empty();

        private final AtomicInteger startCalls = new AtomicInteger(0);
        private final AtomicInteger actionCalls = new AtomicInteger(0);
        private String lastIdempotencyKey;
        private UUID lastRoundId;
        private BlackjackActionRequest lastActionRequest;
        private UUID lastHistoryAccountId;
        private Pageable lastPageable;

        StubBlackjackGameEngine() {
            super(null, null, null, null, null, null, null, null, null);
        }

        @Override
        public BlackjackRoundView startRound(UUID accountId, StartBlackjackRequest request, String idempotencyKey) {
            startCalls.incrementAndGet();
            this.lastIdempotencyKey = idempotencyKey;
            if (startException != null) {
                throw startException;
            }
            return nextStartView;
        }

        @Override
        public BlackjackRoundView performAction(UUID accountId,
                                                UUID roundId,
                                                BlackjackActionRequest request,
                                                String actionIdempotencyKey) {
            actionCalls.incrementAndGet();
            this.lastRoundId = roundId;
            this.lastActionRequest = request;
            this.lastIdempotencyKey = actionIdempotencyKey;
            if (actionException != null) {
                throw actionException;
            }
            return nextActionView;
        }

        @Override
        public Optional<BlackjackRoundView> getActiveRound(UUID accountId) {
            return nextActiveRound;
        }

        @Override
        public BlackjackRoundView getRound(UUID accountId, UUID roundId) {
            if (getRoundException != null) {
                throw getRoundException;
            }
            return nextGetRoundView;
        }

        @Override
        public Page<BlackjackRoundView> getHistory(UUID accountId, Pageable pageable) {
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

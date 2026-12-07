package com.casino.core.admin;

import com.casino.core.event.OutboxEvent;
import com.casino.core.event.OutboxEventRepository;
import com.casino.core.event.OutboxRelayService;
import com.casino.core.event.OutboxStatus;
import com.casino.core.event.worker.DeadLetterEvent;
import com.casino.core.event.worker.DeadLetterEventRepository;
import com.casino.core.exception.GlobalExceptionHandler;
import com.casino.core.observability.CasinoMetricsRegistry;
import com.casino.core.repository.AccountRepository;
import com.casino.core.ws.WebSocketPresenceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.web.socket.messaging.SessionConnectedEvent;

import java.lang.reflect.Proxy;
import java.security.Principal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AdminDashboardControllerTest {

    private static final String ADMIN_KEY = "test-admin-secret-key";

    private MockMvc mockMvc;
    private boolean dbShouldFail;
    private boolean redisShouldFail;
    private long totalAccountsCount;
    private long pendingCount;
    private long sentCount;
    private long failedCount;
    private boolean inTransaction;
    private boolean relayCalledAfterCommit;
    private boolean allFailedResetBeforeRelay;
    private int relayedResult;
    private List<OutboxEvent> outboxEvents;
    private List<DeadLetterEvent> deadLetterEvents;

    private AccountRepository accountRepository;
    private StringRedisTemplate redisTemplate;
    private WebSocketPresenceService presenceService;
    private OutboxEventRepository outboxEventRepository;
    private OutboxRelayService outboxRelayService;
    private DeadLetterEventRepository deadLetterEventRepository;
    private CasinoMetricsRegistry metricsRegistry;
    private PlatformTransactionManager transactionManager;

    @BeforeEach
    void setUp() {
        dbShouldFail = false;
        redisShouldFail = false;
        totalAccountsCount = 42L;
        pendingCount = 3L;
        sentCount = 15L;
        failedCount = 2L;
        inTransaction = false;
        relayCalledAfterCommit = false;
        allFailedResetBeforeRelay = false;
        relayedResult = 2;
        outboxEvents = new ArrayList<>();
        deadLetterEvents = new ArrayList<>();

        accountRepository = (AccountRepository) Proxy.newProxyInstance(
                AccountRepository.class.getClassLoader(),
                new Class<?>[]{AccountRepository.class},
                (proxy, method, args) -> {
                    if ("count".equals(method.getName())) {
                        if (dbShouldFail) {
                            throw new RuntimeException("DB unavailable");
                        }
                        return totalAccountsCount;
                    }
                    throw new UnsupportedOperationException("Unexpected call: " + method.getName());
                }
        );

        RedisConnectionFactory connectionFactory = (RedisConnectionFactory) Proxy.newProxyInstance(
                RedisConnectionFactory.class.getClassLoader(),
                new Class<?>[]{RedisConnectionFactory.class},
                (proxy, method, args) -> null
        );
        redisTemplate = new StringRedisTemplate(connectionFactory) {
            @Override
            public <T> T execute(RedisCallback<T> action) {
                if (redisShouldFail) {
                    throw new RuntimeException("Redis unavailable");
                }
                @SuppressWarnings("unchecked")
                T pong = (T) "PONG";
                return pong;
            }
        };

        presenceService = new WebSocketPresenceService();
        UUID accountA = UUID.randomUUID();
        UUID accountB = UUID.randomUUID();
        presenceService.handleSessionConnected(connectedEvent(accountA.toString(), "ws-1"));
        presenceService.handleSessionConnected(connectedEvent(accountA.toString(), "ws-2"));
        presenceService.handleSessionConnected(connectedEvent(accountB.toString(), "ws-3"));

        outboxEventRepository = (OutboxEventRepository) Proxy.newProxyInstance(
                OutboxEventRepository.class.getClassLoader(),
                new Class<?>[]{OutboxEventRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "countByStatus" -> {
                        if (dbShouldFail) {
                            throw new RuntimeException("DB unavailable");
                        }
                        OutboxStatus status = (OutboxStatus) args[0];
                        yield switch (status) {
                            case PENDING -> pendingCount;
                            case SENT -> sentCount;
                            case FAILED -> failedCount;
                        };
                    }
                    case "findByStatus" -> {
                        OutboxStatus status = (OutboxStatus) args[0];
                        yield outboxEvents.stream()
                                .filter(event -> event.getStatus() == status)
                                .toList();
                    }
                    case "saveAll" -> {
                        assertTrue(inTransaction, "saveAll must run inside TransactionTemplate");
                        @SuppressWarnings("unchecked")
                        Iterable<OutboxEvent> saved = (Iterable<OutboxEvent>) args[0];
                        List<OutboxEvent> result = new ArrayList<>();
                        saved.forEach(result::add);
                        yield result;
                    }
                    default -> throw new UnsupportedOperationException("Unexpected call: " + method.getName());
                }
        );

        deadLetterEventRepository = (DeadLetterEventRepository) Proxy.newProxyInstance(
                DeadLetterEventRepository.class.getClassLoader(),
                new Class<?>[]{DeadLetterEventRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "count" -> {
                        if (dbShouldFail) {
                            throw new RuntimeException("DB unavailable");
                        }
                        yield (long) deadLetterEvents.size();
                    }
                    case "findAllByOrderByReceivedAtDesc" -> {
                        Pageable pageable = (Pageable) args[0];
                        List<DeadLetterEvent> sorted = deadLetterEvents.stream()
                                .sorted(Comparator.comparing(DeadLetterEvent::getReceivedAt).reversed())
                                .toList();
                        int start = (int) Math.min(pageable.getOffset(), sorted.size());
                        int end = Math.min(start + pageable.getPageSize(), sorted.size());
                        yield new PageImpl<>(sorted.subList(start, end), pageable, sorted.size());
                    }
                    default -> throw new UnsupportedOperationException("Unexpected call: " + method.getName());
                }
        );

        transactionManager = new AbstractPlatformTransactionManager() {
            @Override
            protected Object doGetTransaction() {
                return new Object();
            }

            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
                inTransaction = true;
            }

            @Override
            protected void doCommit(DefaultTransactionStatus status) {
                inTransaction = false;
            }

            @Override
            protected void doRollback(DefaultTransactionStatus status) {
                inTransaction = false;
            }
        };

        outboxRelayService = new OutboxRelayService(outboxEventRepository, null, transactionManager) {
            @Override
            public int relayPendingEvents() {
                relayCalledAfterCommit = !inTransaction;
                allFailedResetBeforeRelay = outboxEvents.stream()
                        .allMatch(event -> event.getStatus() == OutboxStatus.PENDING
                                && event.getAttempts() == 0
                                && event.getLastError() == null
                                && event.getNextAttemptAt() != null);
                return relayedResult;
            }
        };

        metricsRegistry = new CasinoMetricsRegistry(presenceService, outboxEventRepository, deadLetterEventRepository);
        metricsRegistry.recordHttpRequest("GET", "/api/wallet/balance", 200, 5_000_000L);
        metricsRegistry.recordHttpRequest("POST", "/api/games/dice/bet", 429, 2_000_000L);
        metricsRegistry.recordRateLimitRejection("GAMEPLAY_WRITE");

        mockMvc = buildMockMvc(ADMIN_KEY);
    }

    @Test
    void returns401WhenAdminKeyMissingWrongOrConfiguredBlank() throws Exception {
        mockMvc.perform(get("/api/admin/overview"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/admin/overview").header("X-Admin-Key", "wrong-key"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/admin/dlq"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/admin/dlq").header("X-Admin-Key", "wrong-key"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/admin/outbox/retry-failed"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/admin/outbox/retry-failed").header("X-Admin-Key", "wrong-key"))
                .andExpect(status().isUnauthorized());

        MockMvc blankKeyMvc = buildMockMvc("   ");
        blankKeyMvc.perform(get("/api/admin/overview").header("X-Admin-Key", "   "))
                .andExpect(status().isUnauthorized());
        blankKeyMvc.perform(get("/api/admin/dlq").header("X-Admin-Key", "anything"))
                .andExpect(status().isUnauthorized());
        blankKeyMvc.perform(post("/api/admin/outbox/retry-failed").header("X-Admin-Key", "anything"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void overviewReturnsHealthyMetricsAndHandlesDegradedDbAndRedis() throws Exception {
        deadLetterEvents.add(dlq("casino.stats.dlq", "casino.stats.dlq", Instant.parse("2026-12-07T08:00:00Z")));

        mockMvc.perform(get("/api/admin/overview").header("X-Admin-Key", ADMIN_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dbUp").value(true))
                .andExpect(jsonPath("$.redisUp").value(true))
                .andExpect(jsonPath("$.onlineAccounts").value(2))
                .andExpect(jsonPath("$.activeWsConnections").value(3))
                .andExpect(jsonPath("$.outboxPending").value(3))
                .andExpect(jsonPath("$.outboxSent").value(15))
                .andExpect(jsonPath("$.outboxFailed").value(2))
                .andExpect(jsonPath("$.dlqCount").value(1))
                .andExpect(jsonPath("$.totalAccounts").value(42))
                .andExpect(jsonPath("$.totalHttpRequests").value(2))
                .andExpect(jsonPath("$.totalRateLimitRejections").value(1))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        dbShouldFail = true;
        redisShouldFail = true;

        mockMvc.perform(get("/api/admin/overview").header("X-Admin-Key", ADMIN_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dbUp").value(false))
                .andExpect(jsonPath("$.redisUp").value(false))
                .andExpect(jsonPath("$.totalAccounts").value(0))
                .andExpect(jsonPath("$.onlineAccounts").value(2))
                .andExpect(jsonPath("$.activeWsConnections").value(3))
                .andExpect(jsonPath("$.totalHttpRequests").value(2))
                .andExpect(jsonPath("$.totalRateLimitRejections").value(1));
    }

    @Test
    void dlqReturnsPaginatedResultsAnd400OnInvalidPagination() throws Exception {
        DeadLetterEvent older = dlq("casino.stats.dlq", "casino.stats.dlq", Instant.parse("2026-12-07T08:00:00Z"));
        DeadLetterEvent newer = dlq("casino.audit.dlq", "casino.audit.dlq", Instant.parse("2026-12-07T08:10:00Z"));
        deadLetterEvents.addAll(List.of(older, newer));

        mockMvc.perform(get("/api/admin/dlq")
                        .header("X-Admin-Key", ADMIN_KEY)
                        .param("page", "0")
                        .param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].id").value(newer.getId().toString()))
                .andExpect(jsonPath("$.content[0].originalQueue").value("casino.audit.dlq"));

        mockMvc.perform(get("/api/admin/dlq")
                        .header("X-Admin-Key", ADMIN_KEY)
                        .param("page", "-1"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/admin/dlq")
                        .header("X-Admin-Key", ADMIN_KEY)
                        .param("size", "0"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/admin/dlq")
                        .header("X-Admin-Key", ADMIN_KEY)
                        .param("size", "101"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void retryFailedResetsFailedEventsInsideTransactionBeforeRelaying() throws Exception {
        OutboxEvent failed1 = failedOutboxEvent("previous failure 1");
        OutboxEvent failed2 = failedOutboxEvent("previous failure 2");
        OutboxEvent alreadyPending = pendingOutboxEvent();
        outboxEvents.addAll(List.of(failed1, failed2, alreadyPending));
        relayedResult = 2;

        mockMvc.perform(post("/api/admin/outbox/retry-failed")
                        .header("X-Admin-Key", ADMIN_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.requeued").value(2))
                .andExpect(jsonPath("$.relayed").value(2));

        assertTrue(relayCalledAfterCommit, "relayPendingEvents must be called after TransactionTemplate commits");
        assertTrue(allFailedResetBeforeRelay, "failed events must be reset to PENDING before relayPendingEvents runs");
        assertFalse(inTransaction);

        assertEquals(OutboxStatus.PENDING, failed1.getStatus());
        assertEquals(0, failed1.getAttempts());
        assertNull(failed1.getLastError());
        assertNotNull(failed1.getNextAttemptAt());

        assertEquals(OutboxStatus.PENDING, failed2.getStatus());
        assertEquals(0, failed2.getAttempts());
        assertNull(failed2.getLastError());
        assertNotNull(failed2.getNextAttemptAt());
    }

    private MockMvc buildMockMvc(String configuredKey) {
        AdminDashboardController controller = new AdminDashboardController(
                accountRepository,
                redisTemplate,
                presenceService,
                outboxEventRepository,
                outboxRelayService,
                deadLetterEventRepository,
                metricsRegistry,
                transactionManager,
                configuredKey
        );
        ObjectMapper objectMapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        return MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper))
                .build();
    }

    private static SessionConnectedEvent connectedEvent(String principalName, String sessionId) {
        Principal principal = () -> principalName;
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECTED);
        accessor.setSessionId(sessionId);
        accessor.setUser(principal);
        Message<byte[]> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
        return new SessionConnectedEvent(new Object(), message, principal);
    }

    private static DeadLetterEvent dlq(String queue, String routingKey, Instant receivedAt) {
        DeadLetterEvent event = new DeadLetterEvent();
        event.setId(UUID.randomUUID());
        event.setOriginalQueue(queue);
        event.setRoutingKey(routingKey);
        event.setPayload("{\"bad\":true}");
        event.setErrorMessage("exhausted retries");
        event.setReceivedAt(receivedAt);
        return event;
    }

    private static OutboxEvent failedOutboxEvent(String lastError) {
        OutboxEvent event = new OutboxEvent();
        event.setId(UUID.randomUUID());
        event.setEventId(UUID.randomUUID());
        event.setEventType("GameResolved");
        event.setAggregateId(UUID.randomUUID());
        event.setRoutingKey("casino.game.resolved");
        event.setPayloadJson("{}");
        event.setVersion(1);
        event.setStatus(OutboxStatus.FAILED);
        event.setAttempts(5);
        event.setNextAttemptAt(Instant.now().minusSeconds(60));
        event.setLastError(lastError);
        return event;
    }

    private static OutboxEvent pendingOutboxEvent() {
        OutboxEvent event = new OutboxEvent();
        event.setId(UUID.randomUUID());
        event.setEventId(UUID.randomUUID());
        event.setEventType("GameResolved");
        event.setAggregateId(UUID.randomUUID());
        event.setRoutingKey("casino.game.resolved");
        event.setPayloadJson("{}");
        event.setVersion(1);
        event.setStatus(OutboxStatus.PENDING);
        event.setAttempts(0);
        event.setNextAttemptAt(Instant.now());
        return event;
    }
}

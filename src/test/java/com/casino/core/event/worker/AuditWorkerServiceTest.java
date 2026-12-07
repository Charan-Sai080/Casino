package com.casino.core.event.worker;

import com.casino.core.event.GameResolvedEvent;
import com.casino.core.event.GameResolvedPayload;
import com.casino.core.game.GameType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuditWorkerServiceTest {

    private Set<String> processedKeys;
    private List<AuditLog> savedLogs;
    private AuditWorkerService auditWorkerService;

    @BeforeEach
    void setUp() {
        processedKeys = new HashSet<>();
        savedLogs = new ArrayList<>();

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

        AuditLogRepository auditLogRepository = (AuditLogRepository) Proxy.newProxyInstance(
                AuditLogRepository.class.getClassLoader(),
                new Class<?>[]{AuditLogRepository.class},
                (proxy, method, args) -> {
                    if ("saveAndFlush".equals(method.getName())) {
                        AuditLog log = (AuditLog) args[0];
                        savedLogs.add(log);
                        return log;
                    }
                    throw new UnsupportedOperationException("Unexpected call: " + method.getName());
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

        ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        IdempotentEventExecutor executor = new IdempotentEventExecutor(processedEventRepository, txManager);
        auditWorkerService = new AuditWorkerService(executor, auditLogRepository, objectMapper);
    }

    @Test
    void processesEventOnceAndIgnoresDuplicateRedelivery() {
        UUID roundId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        Instant settledAt = Instant.parse("2026-12-07T07:15:00Z");

        GameResolvedEvent event = GameResolvedEvent.of(new GameResolvedPayload(
                roundId,
                accountId,
                GameType.BLACKJACK,
                new BigDecimal("100.0000"),
                new BigDecimal("250.0000"),
                new BigDecimal("150.0000"),
                true,
                "PLAYER_BLACKJACK",
                settledAt
        ));

        assertTrue(auditWorkerService.handleGameResolved(event));
        assertFalse(auditWorkerService.handleGameResolved(event));

        assertEquals(1, savedLogs.size());
        AuditLog log = savedLogs.get(0);
        assertEquals(event.eventId(), log.getEventId());
        assertEquals("GameResolved", log.getEventType());
        assertEquals(roundId, log.getAggregateId());
        assertEquals(accountId, log.getAccountId());
        assertEquals(GameType.BLACKJACK, log.getGameType());
        assertEquals(settledAt, log.getOccurredAt());
        assertNotNull(log.getPayloadJson());
        assertTrue(log.getPayloadJson().contains("PLAYER_BLACKJACK"));
    }
}

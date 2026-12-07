package com.casino.core.event;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OutboxRelayServiceTest {

    @Test
    void relayPendingEventsMarksEventSentAndSetsPublishedAt() {
        Map<UUID, OutboxEvent> store = new LinkedHashMap<>();
        OutboxEvent pending = createPendingEvent("game.resolved.dice", "{\"ok\":true}");
        store.put(pending.getId(), pending);

        RecordingRabbitTemplate rabbitTemplate = new RecordingRabbitTemplate(null);
        OutboxRelayService service = createService(store, rabbitTemplate);

        int sent = service.relayPendingEvents();

        assertEquals(1, sent);
        assertEquals(OutboxStatus.SENT, pending.getStatus());
        assertNotNull(pending.getPublishedAt());
        assertNull(pending.getLastError());
        assertEquals(1, rabbitTemplate.sentCalls.size());

        SentCall call = rabbitTemplate.sentCalls.get(0);
        assertEquals(RabbitEventConfig.EVENTS_EXCHANGE, call.exchange());
        assertEquals("game.resolved.dice", call.routingKey());
        assertEquals("{\"ok\":true}", new String(call.message().getBody(), StandardCharsets.UTF_8));
        assertEquals(pending.getEventId().toString(), call.message().getMessageProperties().getMessageId());
    }

    @Test
    void brokerFailureIncrementsAttemptsWithExponentialBackoffAndTransitionsToFailedOnMaxAttempts() {
        Map<UUID, OutboxEvent> store = new LinkedHashMap<>();
        OutboxEvent pending = createPendingEvent("game.resolved.blackjack", "{}");
        store.put(pending.getId(), pending);

        String longError = "E".repeat(700);
        RecordingRabbitTemplate rabbitTemplate = new RecordingRabbitTemplate(new AmqpException(longError));
        OutboxRelayService service = createService(store, rabbitTemplate);

        // Attempt 1..4 -> remains PENDING with exponential backoff
        for (int attempt = 1; attempt < OutboxRelayService.MAX_ATTEMPTS; attempt++) {
            pending.setNextAttemptAt(Instant.now().minusSeconds(1));
            Instant before = Instant.now();
            int sent = service.relayPendingEvents();

            assertEquals(0, sent);
            assertEquals(OutboxStatus.PENDING, pending.getStatus());
            assertEquals(attempt, pending.getAttempts());
            assertNull(pending.getPublishedAt());
            assertEquals(512, pending.getLastError().length());

            long expectedBackoffMs = OutboxRelayService.BASE_BACKOFF_MS * (1L << (attempt - 1));
            assertTrue(!pending.getNextAttemptAt().isBefore(before.plusMillis(expectedBackoffMs - 50)));
        }

        // Attempt 5 -> transitions to FAILED
        pending.setNextAttemptAt(Instant.now().minusSeconds(1));
        int sent = service.relayPendingEvents();
        assertEquals(0, sent);
        assertEquals(OutboxRelayService.MAX_ATTEMPTS, pending.getAttempts());
        assertEquals(OutboxStatus.FAILED, pending.getStatus());
    }

    @Test
    void nullRabbitTemplateLeavesPendingEventUntouched() {
        Map<UUID, OutboxEvent> store = new LinkedHashMap<>();
        OutboxEvent pending = createPendingEvent("game.resolved.dice", "{}");
        store.put(pending.getId(), pending);

        OutboxRelayService service = createService(store, null);

        int sent = service.relayPendingEvents();
        service.onOutboxCreated(new OutboxCreatedEvent(pending.getId()));

        assertEquals(0, sent);
        assertEquals(OutboxStatus.PENDING, pending.getStatus());
        assertEquals(0, pending.getAttempts());
        assertNull(pending.getPublishedAt());
    }

    @Test
    void onOutboxCreatedRelaysImmediatelyAfterCommit() {
        Map<UUID, OutboxEvent> store = new LinkedHashMap<>();
        OutboxEvent pending = createPendingEvent("game.resolved.dice", "{\"fast\":true}");
        store.put(pending.getId(), pending);

        RecordingRabbitTemplate rabbitTemplate = new RecordingRabbitTemplate(null);
        OutboxRelayService service = createService(store, rabbitTemplate);

        service.onOutboxCreated(new OutboxCreatedEvent(pending.getId()));

        assertEquals(OutboxStatus.SENT, pending.getStatus());
        assertNotNull(pending.getPublishedAt());
        assertEquals(1, rabbitTemplate.sentCalls.size());
    }

    private static OutboxEvent createPendingEvent(String routingKey, String payloadJson) {
        OutboxEvent event = new OutboxEvent();
        event.setId(UUID.randomUUID());
        event.setEventId(UUID.randomUUID());
        event.setEventType("GameResolved");
        event.setAggregateId(UUID.randomUUID());
        event.setRoutingKey(routingKey);
        event.setPayloadJson(payloadJson);
        event.setVersion(1);
        event.setStatus(OutboxStatus.PENDING);
        event.setAttempts(0);
        event.setNextAttemptAt(Instant.now().minusSeconds(1));
        event.setCreatedAt(Instant.now().minusSeconds(2));
        return event;
    }

    private static OutboxRelayService createService(Map<UUID, OutboxEvent> store, RabbitTemplate rabbitTemplate) {
        OutboxEventRepository repository = (OutboxEventRepository) Proxy.newProxyInstance(
                OutboxEventRepository.class.getClassLoader(),
                new Class<?>[]{OutboxEventRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "findDuePendingBatchForUpdate" -> {
                        Instant now = (Instant) args[0];
                        int limit = (Integer) args[1];
                        yield store.values().stream()
                                .filter(e -> e.getStatus() == OutboxStatus.PENDING
                                        && !e.getNextAttemptAt().isAfter(now))
                                .limit(limit)
                                .toList();
                    }
                    case "findByIdForUpdate" -> Optional.ofNullable(store.get((UUID) args[0]));
                    case "save", "saveAndFlush" -> {
                        OutboxEvent e = (OutboxEvent) args[0];
                        store.put(e.getId(), e);
                        yield e;
                    }
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "InMemoryOutboxEventRepository";
                    default -> null;
                }
        );

        ObjectProvider<RabbitTemplate> provider = new ObjectProvider<>() {
            @Override
            public RabbitTemplate getObject(Object... args) throws BeansException {
                return rabbitTemplate;
            }

            @Override
            public RabbitTemplate getIfAvailable() throws BeansException {
                return rabbitTemplate;
            }

            @Override
            public RabbitTemplate getIfUnique() throws BeansException {
                return rabbitTemplate;
            }

            @Override
            public RabbitTemplate getObject() throws BeansException {
                return rabbitTemplate;
            }

            @Override
            public Iterator<RabbitTemplate> iterator() {
                return rabbitTemplate == null ? List.<RabbitTemplate>of().iterator() : List.of(rabbitTemplate).iterator();
            }
        };

        PlatformTransactionManager txManager = new AbstractPlatformTransactionManager() {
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

        return new OutboxRelayService(repository, provider, txManager);
    }

    private record SentCall(String exchange, String routingKey, Message message) {
    }

    private static class RecordingRabbitTemplate extends RabbitTemplate {
        private final RuntimeException failureToThrow;
        private final List<SentCall> sentCalls = new ArrayList<>();

        RecordingRabbitTemplate(RuntimeException failureToThrow) {
            this.failureToThrow = failureToThrow;
        }

        @Override
        public void send(String exchange, String routingKey, Message message) throws AmqpException {
            if (failureToThrow != null) {
                throw failureToThrow;
            }
            sentCalls.add(new SentCall(exchange, routingKey, message));
        }
    }
}

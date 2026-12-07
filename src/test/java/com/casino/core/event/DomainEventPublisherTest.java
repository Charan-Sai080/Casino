package com.casino.core.event;

import com.casino.core.game.GameType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DomainEventPublisherTest {

    private final ObjectMapper objectMapper = JsonMapper.builder().findAndAddModules().build();

    @Test
    void recordGameResolvedPersistsDiceOutboxEventAndPublishesCreatedSignal() throws Exception {
        List<OutboxEvent> savedEvents = new ArrayList<>();
        List<Object> publishedAppEvents = new ArrayList<>();
        DomainEventPublisher publisher = createPublisher(savedEvents, publishedAppEvents);

        UUID roundId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        Instant settledAt = Instant.parse("2026-12-07T07:10:00Z");
        GameResolvedPayload payload = new GameResolvedPayload(
                roundId,
                accountId,
                GameType.DICE,
                new BigDecimal("25.0000"),
                new BigDecimal("49.5000"),
                new BigDecimal("24.5000"),
                true,
                "ROLL_UNDER_WIN",
                settledAt
        );

        OutboxEvent outbox = publisher.recordGameResolved(payload);

        assertEquals(1, savedEvents.size());
        assertNotNull(outbox.getId());
        assertNotNull(outbox.getEventId());
        assertEquals("GameResolved", outbox.getEventType());
        assertEquals(roundId, outbox.getAggregateId());
        assertEquals("game.resolved.dice", outbox.getRoutingKey());
        assertEquals(1, outbox.getVersion());
        assertEquals(OutboxStatus.PENDING, outbox.getStatus());
        assertEquals(0, outbox.getAttempts());
        assertNotNull(outbox.getNextAttemptAt());

        GameResolvedEvent deserialized = objectMapper.readValue(outbox.getPayloadJson(), GameResolvedEvent.class);
        assertEquals(outbox.getEventId(), deserialized.eventId());
        assertEquals("GameResolved", deserialized.eventType());
        assertEquals(roundId, deserialized.aggregateId());
        assertEquals(1, deserialized.version());
        assertNotNull(deserialized.timestamp());
        assertEquals(payload, deserialized.payload());

        assertEquals(1, publishedAppEvents.size());
        assertTrue(publishedAppEvents.get(0) instanceof OutboxCreatedEvent);
        assertEquals(outbox.getId(), ((OutboxCreatedEvent) publishedAppEvents.get(0)).outboxId());
    }

    @Test
    void recordGameResolvedSetsBlackjackRoutingKey() {
        List<OutboxEvent> savedEvents = new ArrayList<>();
        List<Object> publishedAppEvents = new ArrayList<>();
        DomainEventPublisher publisher = createPublisher(savedEvents, publishedAppEvents);

        GameResolvedPayload payload = new GameResolvedPayload(
                UUID.randomUUID(),
                UUID.randomUUID(),
                GameType.BLACKJACK,
                new BigDecimal("100.0000"),
                new BigDecimal("250.0000"),
                new BigDecimal("150.0000"),
                true,
                "PLAYER_BLACKJACK",
                Instant.now()
        );

        OutboxEvent outbox = publisher.recordGameResolved(payload);
        assertEquals("game.resolved.blackjack", outbox.getRoutingKey());
    }

    @Test
    void recordGameResolvedRejectsNullPayloadAndMissingIdentifiers() {
        DomainEventPublisher publisher = createPublisher(new ArrayList<>(), new ArrayList<>());

        assertThrows(NullPointerException.class, () -> publisher.recordGameResolved(null));

        GameResolvedPayload nullRound = new GameResolvedPayload(
                null, UUID.randomUUID(), GameType.DICE,
                BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ONE.negate(), false, "LOSS", Instant.now()
        );
        assertThrows(NullPointerException.class, () -> publisher.recordGameResolved(nullRound));

        GameResolvedPayload nullAccount = new GameResolvedPayload(
                UUID.randomUUID(), null, GameType.DICE,
                BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ONE.negate(), false, "LOSS", Instant.now()
        );
        assertThrows(NullPointerException.class, () -> publisher.recordGameResolved(nullAccount));

        GameResolvedPayload nullGameType = new GameResolvedPayload(
                UUID.randomUUID(), UUID.randomUUID(), null,
                BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ONE.negate(), false, "LOSS", Instant.now()
        );
        assertThrows(NullPointerException.class, () -> publisher.recordGameResolved(nullGameType));
    }

    private DomainEventPublisher createPublisher(List<OutboxEvent> savedEvents, List<Object> publishedAppEvents) {
        OutboxEventRepository repository = (OutboxEventRepository) Proxy.newProxyInstance(
                OutboxEventRepository.class.getClassLoader(),
                new Class<?>[]{OutboxEventRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "saveAndFlush", "save" -> {
                        OutboxEvent event = (OutboxEvent) args[0];
                        savedEvents.add(event);
                        yield event;
                    }
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "StubOutboxEventRepository";
                    default -> null;
                }
        );
        ApplicationEventPublisher appEventPublisher = publishedAppEvents::add;
        return new DomainEventPublisher(repository, objectMapper, appEventPublisher);
    }
}

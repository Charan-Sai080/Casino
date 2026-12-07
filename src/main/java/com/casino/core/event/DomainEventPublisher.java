package com.casino.core.event;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Persists domain events into the transactional outbox and signals post-commit relay.
 */
@Service
public class DomainEventPublisher {

    private final OutboxEventRepository outboxEventRepository;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher applicationEventPublisher;

    public DomainEventPublisher(
            OutboxEventRepository outboxEventRepository,
            ObjectMapper objectMapper,
            ApplicationEventPublisher applicationEventPublisher
    ) {
        this.outboxEventRepository = outboxEventRepository;
        this.objectMapper = objectMapper;
        this.applicationEventPublisher = applicationEventPublisher;
    }

    @Transactional
    public OutboxEvent recordGameResolved(GameResolvedPayload payload) {
        Objects.requireNonNull(payload, "payload must not be null");
        Objects.requireNonNull(payload.roundId(), "payload.roundId must not be null");
        Objects.requireNonNull(payload.accountId(), "payload.accountId must not be null");
        Objects.requireNonNull(payload.gameType(), "payload.gameType must not be null");

        GameResolvedEvent event = GameResolvedEvent.of(payload);
        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize GameResolvedEvent", ex);
        }

        OutboxEvent outbox = new OutboxEvent();
        outbox.setId(UUID.randomUUID());
        outbox.setEventId(event.eventId());
        outbox.setEventType(event.eventType());
        outbox.setAggregateId(event.aggregateId());
        outbox.setRoutingKey("game.resolved." + payload.gameType().name().toLowerCase(Locale.ROOT));
        outbox.setPayloadJson(payloadJson);
        outbox.setVersion(event.version());
        outbox.setStatus(OutboxStatus.PENDING);
        outbox.setAttempts(0);
        outbox.setNextAttemptAt(Instant.now());

        OutboxEvent saved = outboxEventRepository.saveAndFlush(outbox);
        applicationEventPublisher.publishEvent(new OutboxCreatedEvent(saved.getId()));
        return saved;
    }
}

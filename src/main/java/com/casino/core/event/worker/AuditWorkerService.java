package com.casino.core.event.worker;

import com.casino.core.event.GameResolvedEvent;
import com.casino.core.event.GameResolvedPayload;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Idempotent consumer worker that persists resolved game events into {@code audit_logs}.
 */
@Service
public class AuditWorkerService {

    public static final String CONSUMER_GROUP = "audit-worker";

    private final IdempotentEventExecutor idempotentEventExecutor;
    private final AuditLogRepository auditLogRepository;
    private final ObjectMapper objectMapper;

    public AuditWorkerService(
            IdempotentEventExecutor idempotentEventExecutor,
            AuditLogRepository auditLogRepository,
            ObjectMapper objectMapper
    ) {
        this.idempotentEventExecutor = idempotentEventExecutor;
        this.auditLogRepository = auditLogRepository;
        this.objectMapper = objectMapper;
    }

    public boolean handleGameResolved(GameResolvedEvent event) {
        Objects.requireNonNull(event, "event must not be null");
        Objects.requireNonNull(event.eventId(), "event.eventId must not be null");
        Objects.requireNonNull(event.eventType(), "event.eventType must not be null");
        Objects.requireNonNull(event.aggregateId(), "event.aggregateId must not be null");
        GameResolvedPayload payload = Objects.requireNonNull(event.payload(), "event.payload must not be null");
        Objects.requireNonNull(payload.accountId(), "payload.accountId must not be null");
        Objects.requireNonNull(payload.gameType(), "payload.gameType must not be null");

        return idempotentEventExecutor.executeIdempotently(
                CONSUMER_GROUP,
                event.eventId(),
                event.eventType(),
                () -> {
                    String payloadJson;
                    try {
                        payloadJson = objectMapper.writeValueAsString(event);
                    } catch (JsonProcessingException ex) {
                        throw new IllegalStateException("Failed to serialize GameResolvedEvent for audit log", ex);
                    }

                    Instant occurredAt = payload.settledAt() != null
                            ? payload.settledAt()
                            : (event.timestamp() != null ? event.timestamp() : Instant.now());

                    AuditLog log = new AuditLog();
                    log.setId(UUID.randomUUID());
                    log.setEventId(event.eventId());
                    log.setEventType(event.eventType());
                    log.setAggregateId(event.aggregateId());
                    log.setAccountId(payload.accountId());
                    log.setGameType(payload.gameType());
                    log.setPayloadJson(payloadJson);
                    log.setOccurredAt(occurredAt);
                    auditLogRepository.saveAndFlush(log);
                }
        );
    }
}

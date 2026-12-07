package com.casino.core.event.worker.dto;

import com.casino.core.event.worker.AuditLog;
import com.casino.core.game.GameType;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Compliance audit log entry DTO returned by {@link com.casino.core.event.worker.AuditController}.
 */
public record AuditLogDto(
        UUID id,
        UUID eventId,
        String eventType,
        UUID aggregateId,
        GameType gameType,
        String payloadJson,
        Instant occurredAt,
        Instant recordedAt
) {
    public static AuditLogDto from(AuditLog log) {
        Objects.requireNonNull(log, "log must not be null");
        return new AuditLogDto(
                log.getId(),
                log.getEventId(),
                log.getEventType(),
                log.getAggregateId(),
                log.getGameType(),
                log.getPayloadJson(),
                log.getOccurredAt(),
                log.getRecordedAt()
        );
    }
}

package com.casino.core.event.worker.dto;

import com.casino.core.event.worker.DeadLetterEvent;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Dead-letter event DTO returned by {@link com.casino.core.event.worker.AuditController}.
 */
public record DeadLetterEventDto(
        UUID id,
        String originalQueue,
        String routingKey,
        String payload,
        String errorMessage,
        Instant receivedAt
) {
    public static DeadLetterEventDto from(DeadLetterEvent event) {
        Objects.requireNonNull(event, "event must not be null");
        return new DeadLetterEventDto(
                event.getId(),
                event.getOriginalQueue(),
                event.getRoutingKey(),
                event.getPayload(),
                event.getErrorMessage(),
                event.getReceivedAt()
        );
    }
}

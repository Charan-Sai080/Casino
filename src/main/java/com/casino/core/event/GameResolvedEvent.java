package com.casino.core.event;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Versioned domain event envelope emitted when a game round settles.
 */
public record GameResolvedEvent(
        UUID eventId,
        String eventType,
        UUID aggregateId,
        Instant timestamp,
        int version,
        GameResolvedPayload payload
) {
    public static final String EVENT_TYPE = "GameResolved";
    public static final int CURRENT_VERSION = 1;

    public static GameResolvedEvent of(GameResolvedPayload payload) {
        Objects.requireNonNull(payload, "payload must not be null");
        Objects.requireNonNull(payload.roundId(), "payload.roundId must not be null");
        return new GameResolvedEvent(
                UUID.randomUUID(),
                EVENT_TYPE,
                payload.roundId(),
                Instant.now(),
                CURRENT_VERSION,
                payload
        );
    }
}

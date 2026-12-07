package com.casino.core.event;

import java.util.UUID;

/**
 * Internal Spring application event published inside the domain transaction
 * to trigger immediate post-commit outbox relay.
 */
public record OutboxCreatedEvent(UUID outboxId) {
}

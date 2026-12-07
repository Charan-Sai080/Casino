package com.casino.core.admin;

/**
 * Result of requeuing failed outbox events and triggering an immediate relay pass.
 */
public record OutboxRetryResponse(
        int requeued,
        int relayed
) {
}

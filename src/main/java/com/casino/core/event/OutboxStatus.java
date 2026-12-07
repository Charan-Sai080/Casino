package com.casino.core.event;

/**
 * Delivery lifecycle states for transactional outbox records.
 */
public enum OutboxStatus {
    PENDING,
    SENT,
    FAILED
}

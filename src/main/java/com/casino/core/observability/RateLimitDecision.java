package com.casino.core.observability;

/**
 * Outcome of a rate-limit evaluation for a single request.
 */
public record RateLimitDecision(
        boolean allowed,
        int limit,
        long remaining,
        long retryAfterSeconds
) {
}

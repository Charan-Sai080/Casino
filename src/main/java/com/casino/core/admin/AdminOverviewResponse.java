package com.casino.core.admin;

import java.time.Instant;

/**
 * Aggregated operational health and metrics snapshot for the Admin Dashboard.
 */
public record AdminOverviewResponse(
        boolean dbUp,
        boolean redisUp,
        int onlineAccounts,
        int activeWsConnections,
        long outboxPending,
        long outboxSent,
        long outboxFailed,
        long dlqCount,
        long totalAccounts,
        long totalHttpRequests,
        long totalRateLimitRejections,
        Instant timestamp
) {
}

package com.casino.core.event.worker;

/**
 * Supported leaderboard metrics backed by Redis sorted sets and PostgreSQL fallback queries.
 */
public enum LeaderboardMetric {
    NET_PROFIT("leaderboard:net_profit"),
    WAGERED("leaderboard:wagered");

    private final String redisKey;

    LeaderboardMetric(String redisKey) {
        this.redisKey = redisKey;
    }

    public String redisKey() {
        return redisKey;
    }
}

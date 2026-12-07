package com.casino.core.observability;

/**
 * Rate-limit tiers protecting gameplay writes, admin endpoints, and standard API traffic.
 */
public enum RateLimitTier {

    GAMEPLAY_WRITE(30, 60),
    ADMIN(60, 60),
    STANDARD(120, 60);

    private final int maxRequestsPerWindow;
    private final int windowSeconds;

    RateLimitTier(int maxRequestsPerWindow, int windowSeconds) {
        this.maxRequestsPerWindow = maxRequestsPerWindow;
        this.windowSeconds = windowSeconds;
    }

    public int maxRequestsPerWindow() {
        return maxRequestsPerWindow;
    }

    public int windowSeconds() {
        return windowSeconds;
    }
}

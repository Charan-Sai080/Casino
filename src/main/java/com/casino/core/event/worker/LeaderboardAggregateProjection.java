package com.casino.core.event.worker;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Projection for aggregated leaderboard scores from {@code player_stats}.
 */
public interface LeaderboardAggregateProjection {

    UUID getAccountId();

    BigDecimal getScore();
}

package com.casino.core.event.worker;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Ranked leaderboard entry returned by {@link LeaderboardQueryService}.
 */
public record LeaderboardEntryDto(
        int rank,
        UUID accountId,
        BigDecimal score
) {
}

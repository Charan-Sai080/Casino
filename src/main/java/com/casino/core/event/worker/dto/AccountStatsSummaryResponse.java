package com.casino.core.event.worker.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Aggregated account-wide statistics summary plus per-game breakdown.
 */
public record AccountStatsSummaryResponse(
        UUID accountId,
        long totalBets,
        long totalWins,
        BigDecimal totalWagered,
        BigDecimal totalPayout,
        BigDecimal netProfit,
        BigDecimal biggestPayout,
        List<PlayerStatsDto> byGame
) {
}

package com.casino.core.event.worker.dto;

import com.casino.core.event.worker.PlayerStats;
import com.casino.core.game.GameType;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * Per-game player statistics DTO returned by {@link com.casino.core.event.worker.StatsController}.
 */
public record PlayerStatsDto(
        GameType gameType,
        long totalBets,
        long totalWins,
        BigDecimal totalWagered,
        BigDecimal totalPayout,
        BigDecimal netProfit,
        BigDecimal biggestPayout,
        Instant lastPlayedAt
) {
    public static PlayerStatsDto from(PlayerStats stats) {
        Objects.requireNonNull(stats, "stats must not be null");
        return new PlayerStatsDto(
                stats.getGameType(),
                stats.getTotalBets(),
                stats.getTotalWins(),
                stats.getTotalWagered(),
                stats.getTotalPayout(),
                stats.getNetProfit(),
                stats.getBiggestPayout(),
                stats.getLastPlayedAt()
        );
    }
}

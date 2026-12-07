package com.casino.core.event;

import com.casino.core.game.GameType;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Immutable payload for a resolved game round domain event.
 */
public record GameResolvedPayload(
        UUID roundId,
        UUID accountId,
        GameType gameType,
        BigDecimal betAmount,
        BigDecimal payout,
        BigDecimal netProfit,
        boolean won,
        String outcome,
        Instant settledAt
) {
}

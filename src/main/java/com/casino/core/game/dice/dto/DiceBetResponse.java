package com.casino.core.game.dice.dto;

import com.casino.core.game.dice.DiceCondition;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Complete result payload for a settled Dice round.
 */
public record DiceBetResponse(
        UUID betId,
        BigDecimal betAmount,
        BigDecimal target,
        DiceCondition condition,
        BigDecimal winChance,
        BigDecimal multiplier,
        BigDecimal rollResult,
        boolean won,
        BigDecimal payout,
        BigDecimal newBalance,
        String serverSeedHash,
        String clientSeed,
        long nonce,
        Instant createdAt
) {
}

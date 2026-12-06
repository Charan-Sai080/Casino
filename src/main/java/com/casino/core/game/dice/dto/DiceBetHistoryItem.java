package com.casino.core.game.dice.dto;

import com.casino.core.game.dice.DiceBet;
import com.casino.core.game.dice.DiceCondition;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Immutable historical view of a settled Dice round.
 */
public record DiceBetHistoryItem(
        UUID betId,
        BigDecimal betAmount,
        BigDecimal target,
        DiceCondition condition,
        BigDecimal winChance,
        BigDecimal multiplier,
        BigDecimal rollResult,
        boolean won,
        BigDecimal payout,
        String serverSeedHash,
        String clientSeed,
        long nonce,
        Instant createdAt
) {

    public static DiceBetHistoryItem from(DiceBet bet) {
        if (bet == null) {
            throw new IllegalArgumentException("bet must not be null");
        }
        return new DiceBetHistoryItem(
                bet.getId(),
                bet.getBetAmount(),
                bet.getTarget(),
                bet.getCondition(),
                bet.getWinChance(),
                bet.getMultiplier(),
                bet.getRollResult(),
                bet.isWon(),
                bet.getPayout(),
                bet.getServerSeedHash(),
                bet.getClientSeed(),
                bet.getNonce(),
                bet.getCreatedAt()
        );
    }
}

package com.casino.core.fairness.dto;

import com.casino.core.game.GameType;

import java.math.BigDecimal;

/**
 * Stateless provably fair verification result for a given seed pair, nonce, and game type.
 */
public record VerificationResponse(
        GameType gameType,
        String serverSeedHash,
        String hmacHex,
        BigDecimal rollResult
) {
}

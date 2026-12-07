package com.casino.core.fairness.dto;

import com.casino.core.game.GameType;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.util.List;

/**
 * Stateless provably fair verification result for a given seed pair, nonce, and game type.
 */
public record VerificationResponse(
        GameType gameType,
        String serverSeedHash,
        String hmacHex,
        @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal rollResult,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<String> deck
) {

    public VerificationResponse(
            GameType gameType,
            String serverSeedHash,
            String hmacHex,
            BigDecimal rollResult) {
        this(gameType, serverSeedHash, hmacHex, rollResult, null);
    }
}

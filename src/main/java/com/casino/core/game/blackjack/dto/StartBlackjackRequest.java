package com.casino.core.game.blackjack.dto;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;

/**
 * Request payload for starting a new Blackjack round.
 */
public record StartBlackjackRequest(
        @NotNull @Positive @Digits(integer = 15, fraction = 4) BigDecimal betAmount
) {
}

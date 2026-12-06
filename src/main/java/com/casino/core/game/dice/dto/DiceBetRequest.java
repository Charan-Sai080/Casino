package com.casino.core.game.dice.dto;

import com.casino.core.game.dice.DiceCondition;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;

/**
 * Request payload for placing a single Dice round bet.
 */
public record DiceBetRequest(
        @NotNull @Positive @Digits(integer = 15, fraction = 4) BigDecimal betAmount,
        @NotNull @DecimalMin("1.00") @DecimalMax("98.00") @Digits(integer = 3, fraction = 2) BigDecimal target,
        @NotNull DiceCondition condition
) {
}

package com.casino.core.game.blackjack.dto;

import com.casino.core.game.blackjack.BlackjackAction;
import jakarta.validation.constraints.NotNull;

/**
 * Request payload for applying a player action to an active Blackjack round.
 */
public record BlackjackActionRequest(
        @NotNull BlackjackAction action
) {
}

package com.casino.core.game.blackjack.dto;

import com.casino.core.game.blackjack.BlackjackAction;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/**
 * STOMP message payload for applying a player action to an active Blackjack round.
 */
public record StompBlackjackActionMessage(
        @NotNull UUID roundId,
        @NotNull BlackjackAction action
) {
}

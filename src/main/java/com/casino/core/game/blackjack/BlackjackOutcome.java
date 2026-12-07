package com.casino.core.game.blackjack;

/**
 * Terminal resolution outcomes for a completed Blackjack round.
 */
public enum BlackjackOutcome {
    PLAYER_BLACKJACK,
    PLAYER_WIN,
    DEALER_WIN,
    PUSH,
    PLAYER_BUST,
    DEALER_BUST,
    SURRENDER
}

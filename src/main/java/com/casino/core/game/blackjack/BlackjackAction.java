package com.casino.core.game.blackjack;

/**
 * Player decisions supported during {@link BlackjackState#PLAYER_TURN}.
 */
public enum BlackjackAction {
    HIT,
    STAND,
    DOUBLE_DOWN,
    SPLIT,
    SURRENDER
}

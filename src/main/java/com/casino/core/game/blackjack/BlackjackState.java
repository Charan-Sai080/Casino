package com.casino.core.game.blackjack;

/**
 * Lifecycle states of an authoritative single-player Blackjack round.
 */
public enum BlackjackState {
    CREATED,
    BETTING,
    DEALING,
    PLAYER_TURN,
    DEALER_TURN,
    RESOLVING,
    COMPLETED
}

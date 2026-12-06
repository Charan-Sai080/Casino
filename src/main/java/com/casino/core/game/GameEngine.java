package com.casino.core.game;

import java.util.UUID;

/**
 * Contract for single-step / round-capable game engines sharing the core fairness and settlement layers.
 *
 * @param <REQ> game-specific bet or play request type
 * @param <RES> game-specific round result response type
 */
public interface GameEngine<REQ, RES> {

    GameType getGameType();

    RES play(UUID accountId, REQ request, String idempotencyKey);
}

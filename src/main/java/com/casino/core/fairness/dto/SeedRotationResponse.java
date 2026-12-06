package com.casino.core.fairness.dto;

/**
 * Response returned when rotating an active seed pair to reveal the prior secret and commit to a new one.
 */
public record SeedRotationResponse(
        SeedResponse revealedSeed,
        SeedResponse activeSeed
) {
}

package com.casino.core.fairness.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Request payload for updating the player's active client seed.
 */
public record ClientSeedUpdateRequest(
        @NotBlank @Size(max = 64) String clientSeed
) {
}

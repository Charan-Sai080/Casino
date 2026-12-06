package com.casino.core.fairness.dto;

import jakarta.validation.constraints.Size;

/**
 * Optional request payload for rotating the active server seed with a custom next client seed.
 */
public record SeedRotateRequest(
        @Size(max = 64) String nextClientSeed
) {
}

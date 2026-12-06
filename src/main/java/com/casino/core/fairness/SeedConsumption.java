package com.casino.core.fairness;

import java.util.UUID;

/**
 * Internal snapshot produced when consuming a nonce for a game round; never exposed directly over REST.
 */
public record SeedConsumption(
        UUID seedId,
        String serverSeed,
        String serverSeedHash,
        String clientSeed,
        long nonce
) {
}

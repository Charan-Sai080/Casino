package com.casino.core.fairness.dto;

import com.casino.core.fairness.GameSeed;
import com.casino.core.fairness.SeedStatus;

import java.time.Instant;
import java.util.UUID;

/**
 * Public-facing seed view that strictly masks {@code serverSeed} unless the seed is {@link SeedStatus#REVEALED}.
 */
public record SeedResponse(
        UUID seedId,
        String serverSeed,
        String serverSeedHash,
        String clientSeed,
        long nonce,
        SeedStatus status,
        Instant createdAt,
        Instant revealedAt
) {

    public static SeedResponse from(GameSeed seed) {
        if (seed == null) {
            throw new IllegalArgumentException("seed must not be null");
        }
        String exposedServerSeed = seed.getStatus() == SeedStatus.REVEALED ? seed.getServerSeed() : null;
        return new SeedResponse(
                seed.getId(),
                exposedServerSeed,
                seed.getServerSeedHash(),
                seed.getClientSeed(),
                seed.getNonce(),
                seed.getStatus(),
                seed.getCreatedAt(),
                seed.getRevealedAt()
        );
    }
}

package com.casino.core.fairness;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface GameSeedRepository extends JpaRepository<GameSeed, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM GameSeed s WHERE s.account.id = :accountId AND s.status = com.casino.core.fairness.SeedStatus.ACTIVE")
    Optional<GameSeed> findActiveByAccountIdForUpdate(@Param("accountId") UUID accountId);

    Optional<GameSeed> findByAccountIdAndStatus(UUID accountId, SeedStatus status);
}

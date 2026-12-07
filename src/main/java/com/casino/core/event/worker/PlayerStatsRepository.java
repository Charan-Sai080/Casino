package com.casino.core.event.worker;

import com.casino.core.game.GameType;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PlayerStatsRepository extends JpaRepository<PlayerStats, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM PlayerStats s WHERE s.accountId = :accountId AND s.gameType = :gameType")
    Optional<PlayerStats> findByAccountIdAndGameTypeForUpdate(
            @Param("accountId") UUID accountId,
            @Param("gameType") GameType gameType
    );

    List<PlayerStats> findByAccountIdOrderByGameTypeAsc(UUID accountId);

    @Query("SELECT s.accountId AS accountId, SUM(s.netProfit) AS score FROM PlayerStats s GROUP BY s.accountId ORDER BY SUM(s.netProfit) DESC")
    List<LeaderboardAggregateProjection> findTopByNetProfit(Pageable pageable);

    @Query("SELECT s.accountId AS accountId, SUM(s.totalWagered) AS score FROM PlayerStats s GROUP BY s.accountId ORDER BY SUM(s.totalWagered) DESC")
    List<LeaderboardAggregateProjection> findTopByTotalWagered(Pageable pageable);
}

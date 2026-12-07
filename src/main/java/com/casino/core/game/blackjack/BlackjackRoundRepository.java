package com.casino.core.game.blackjack;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface BlackjackRoundRepository extends JpaRepository<BlackjackRound, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM BlackjackRound r WHERE r.id = :roundId AND r.account.id = :accountId")
    Optional<BlackjackRound> findByIdAndAccountIdForUpdate(@Param("roundId") UUID roundId,
                                                           @Param("accountId") UUID accountId);

    Optional<BlackjackRound> findByIdAndAccountId(UUID roundId, UUID accountId);

    Optional<BlackjackRound> findFirstByAccountIdAndStateOrderByCreatedAtDesc(UUID accountId, BlackjackState state);

    boolean existsByAccountIdAndState(UUID accountId, BlackjackState state);

    Page<BlackjackRound> findByAccountIdOrderByCreatedAtDesc(UUID accountId, Pageable pageable);
}

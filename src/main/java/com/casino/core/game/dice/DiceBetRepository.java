package com.casino.core.game.dice;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface DiceBetRepository extends JpaRepository<DiceBet, UUID> {

    Page<DiceBet> findByAccountIdOrderByCreatedAtDesc(UUID accountId, Pageable pageable);

    long countBySeedId(UUID seedId);
}

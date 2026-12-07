package com.casino.core.event.worker;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

/**
 * Repository for querying player-scoped audit logs.
 */
public interface AuditLogRepository extends JpaRepository<AuditLog, UUID> {

    Page<AuditLog> findByAccountIdOrderByOccurredAtDesc(UUID accountId, Pageable pageable);
}

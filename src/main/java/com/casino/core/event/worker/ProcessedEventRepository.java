package com.casino.core.event.worker;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

/**
 * Repository for consumer-group idempotency records.
 */
public interface ProcessedEventRepository extends JpaRepository<ProcessedEvent, UUID> {

    boolean existsByConsumerGroupAndEventId(String consumerGroup, UUID eventId);
}

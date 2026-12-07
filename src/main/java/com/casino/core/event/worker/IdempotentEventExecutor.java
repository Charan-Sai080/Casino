package com.casino.core.event.worker;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

/**
 * Shared at-least-once consumer deduplication guard backed by {@code processed_events}.
 */
@Service
public class IdempotentEventExecutor {

    private final ProcessedEventRepository processedEventRepository;
    private final TransactionTemplate transactionTemplate;

    public IdempotentEventExecutor(
            ProcessedEventRepository processedEventRepository,
            PlatformTransactionManager transactionManager
    ) {
        this.processedEventRepository = processedEventRepository;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * Executes {@code work} at most once per {@code (consumerGroup, eventId)} pair.
     *
     * @return {@code true} if {@code work} executed and committed, {@code false} if already processed.
     */
    public boolean executeIdempotently(String consumerGroup, UUID eventId, String eventType, Runnable work) {
        if (consumerGroup == null || consumerGroup.isBlank()) {
            throw new IllegalArgumentException("consumerGroup must not be blank");
        }
        if (eventId == null) {
            throw new IllegalArgumentException("eventId must not be null");
        }
        if (eventType == null || eventType.isBlank()) {
            throw new IllegalArgumentException("eventType must not be blank");
        }
        if (work == null) {
            throw new IllegalArgumentException("work must not be null");
        }

        if (processedEventRepository.existsByConsumerGroupAndEventId(consumerGroup, eventId)) {
            return false;
        }

        try {
            Boolean executed = transactionTemplate.execute(status -> {
                if (processedEventRepository.existsByConsumerGroupAndEventId(consumerGroup, eventId)) {
                    return false;
                }
                ProcessedEvent processed = new ProcessedEvent();
                processed.setId(UUID.randomUUID());
                processed.setConsumerGroup(consumerGroup);
                processed.setEventId(eventId);
                processed.setEventType(eventType);
                processedEventRepository.saveAndFlush(processed);

                work.run();
                return true;
            });
            return Boolean.TRUE.equals(executed);
        } catch (DataIntegrityViolationException ex) {
            if (processedEventRepository.existsByConsumerGroupAndEventId(consumerGroup, eventId)) {
                return false;
            }
            throw ex;
        }
    }
}

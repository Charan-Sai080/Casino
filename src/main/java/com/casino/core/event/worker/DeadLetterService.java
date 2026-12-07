package com.casino.core.event.worker;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Records dead-lettered RabbitMQ payloads and failure metadata for operational inspection.
 */
@Service
public class DeadLetterService {

    static final int MAX_ERROR_MESSAGE_LENGTH = 1024;
    private static final int MAX_QUEUE_OR_KEY_LENGTH = 128;

    private final DeadLetterEventRepository deadLetterEventRepository;

    public DeadLetterService(DeadLetterEventRepository deadLetterEventRepository) {
        this.deadLetterEventRepository = deadLetterEventRepository;
    }

    @Transactional
    public DeadLetterEvent recordDeadLetter(
            String originalQueue,
            String routingKey,
            String payload,
            String errorMessage
    ) {
        DeadLetterEvent event = new DeadLetterEvent();
        event.setId(UUID.randomUUID());
        event.setOriginalQueue(normalizeRequired(originalQueue, "unknown", MAX_QUEUE_OR_KEY_LENGTH));
        event.setRoutingKey(normalizeRequired(routingKey, "unknown", MAX_QUEUE_OR_KEY_LENGTH));
        event.setPayload(payload != null ? payload : "");
        event.setErrorMessage(truncate(errorMessage, MAX_ERROR_MESSAGE_LENGTH));
        return deadLetterEventRepository.saveAndFlush(event);
    }

    private static String normalizeRequired(String value, String fallback, int maxLength) {
        String resolved = (value == null || value.isBlank()) ? fallback : value.trim();
        return resolved.length() > maxLength ? resolved.substring(0, maxLength) : resolved;
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() > maxLength ? value.substring(0, maxLength) : value;
    }
}

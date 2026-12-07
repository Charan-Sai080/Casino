package com.casino.core.event;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Relays pending outbox events to RabbitMQ both immediately after transaction commit
 * and via periodic scheduled polling fallback.
 */
@Service
public class OutboxRelayService {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelayService.class);

    public static final int MAX_ATTEMPTS = 5;
    public static final long BASE_BACKOFF_MS = 1000L;
    public static final long MAX_BACKOFF_MS = 60_000L;
    public static final int BATCH_SIZE = 50;
    private static final int MAX_ERROR_LENGTH = 512;

    private final OutboxEventRepository outboxEventRepository;
    private final ObjectProvider<RabbitTemplate> rabbitTemplateProvider;
    private final TransactionTemplate transactionTemplate;
    private final TransactionTemplate requiresNewTransactionTemplate;

    public OutboxRelayService(
            OutboxEventRepository outboxEventRepository,
            ObjectProvider<RabbitTemplate> rabbitTemplateProvider,
            PlatformTransactionManager transactionManager
    ) {
        this.outboxEventRepository = outboxEventRepository;
        this.rabbitTemplateProvider = rabbitTemplateProvider;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.requiresNewTransactionTemplate = new TransactionTemplate(transactionManager);
        this.requiresNewTransactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOutboxCreated(OutboxCreatedEvent event) {
        if (event != null && event.outboxId() != null) {
            relayById(event.outboxId());
        }
    }

    public void relayById(UUID outboxId) {
        if (outboxId == null) {
            return;
        }
        RabbitTemplate rabbitTemplate = rabbitTemplateProvider.getIfAvailable();
        if (rabbitTemplate == null) {
            return;
        }
        requiresNewTransactionTemplate.executeWithoutResult(status ->
                outboxEventRepository.findByIdForUpdate(outboxId)
                        .filter(event -> event.getStatus() == OutboxStatus.PENDING)
                        .ifPresent(event -> relaySingle(event, rabbitTemplate))
        );
    }

    public int relayPendingEvents() {
        RabbitTemplate rabbitTemplate = rabbitTemplateProvider.getIfAvailable();
        if (rabbitTemplate == null) {
            return 0;
        }
        Integer sentCount = transactionTemplate.execute(status -> {
            List<OutboxEvent> batch = outboxEventRepository.findDuePendingBatchForUpdate(Instant.now(), BATCH_SIZE);
            if (batch == null || batch.isEmpty()) {
                return 0;
            }
            int sent = 0;
            for (OutboxEvent event : batch) {
                if (event.getStatus() == OutboxStatus.PENDING && relaySingle(event, rabbitTemplate)) {
                    sent++;
                }
            }
            return sent;
        });
        return sentCount != null ? sentCount : 0;
    }

    private boolean relaySingle(OutboxEvent event, RabbitTemplate rabbitTemplate) {
        MessageProperties props = new MessageProperties();
        props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        props.setContentEncoding(StandardCharsets.UTF_8.name());
        props.setMessageId(event.getEventId().toString());
        Message message = new Message(event.getPayloadJson().getBytes(StandardCharsets.UTF_8), props);

        try {
            rabbitTemplate.send(RabbitEventConfig.EVENTS_EXCHANGE, event.getRoutingKey(), message);
            event.setStatus(OutboxStatus.SENT);
            event.setPublishedAt(Instant.now());
            event.setLastError(null);
            outboxEventRepository.save(event);
            return true;
        } catch (Exception ex) {
            int attempts = event.getAttempts() + 1;
            event.setAttempts(attempts);
            if (attempts >= MAX_ATTEMPTS) {
                event.setStatus(OutboxStatus.FAILED);
            } else {
                long backoffMs = Math.min(MAX_BACKOFF_MS, BASE_BACKOFF_MS * (1L << Math.min(attempts - 1, 10)));
                event.setNextAttemptAt(Instant.now().plusMillis(backoffMs));
            }
            event.setLastError(truncateError(ex));
            outboxEventRepository.save(event);
            log.warn("Failed to relay outbox event {} (attempt {}/{}): {}",
                    event.getId(), attempts, MAX_ATTEMPTS, event.getLastError());
            return false;
        }
    }

    private static String truncateError(Exception ex) {
        String message = ex.getMessage();
        if (message == null || message.isBlank()) {
            message = ex.getClass().getSimpleName();
        }
        return message.length() <= MAX_ERROR_LENGTH ? message : message.substring(0, MAX_ERROR_LENGTH);
    }
}

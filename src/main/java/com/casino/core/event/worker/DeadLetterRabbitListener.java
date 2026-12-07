package com.casino.core.event.worker;

import com.casino.core.event.RabbitEventConfig;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * RabbitMQ listener consuming all DLQs and persisting failure context via {@link DeadLetterService}.
 */
@Component
@ConditionalOnBean(ConnectionFactory.class)
@ConditionalOnProperty(
        name = "casino.events.rabbitmq.enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class DeadLetterRabbitListener {

    private final DeadLetterService deadLetterService;

    public DeadLetterRabbitListener(DeadLetterService deadLetterService) {
        this.deadLetterService = deadLetterService;
    }

    @RabbitListener(queues = {
            RabbitEventConfig.STATS_DLQ,
            RabbitEventConfig.LEADERBOARD_DLQ,
            RabbitEventConfig.AUDIT_DLQ
    })
    public void onDeadLetter(Message message) {
        if (message == null) {
            return;
        }
        MessageProperties props = message.getMessageProperties();
        String originalQueue = extractOriginalQueue(props);
        String routingKey = props != null ? props.getReceivedRoutingKey() : null;
        String payload = message.getBody() != null
                ? new String(message.getBody(), StandardCharsets.UTF_8)
                : "";
        String errorMessage = extractErrorMessage(props);

        deadLetterService.recordDeadLetter(originalQueue, routingKey, payload, errorMessage);
    }

    private static String extractOriginalQueue(MessageProperties props) {
        if (props == null) {
            return null;
        }
        Object firstDeathQueue = props.getHeader("x-first-death-queue");
        if (firstDeathQueue != null) {
            String value = String.valueOf(firstDeathQueue);
            if (!value.isBlank()) {
                return value;
            }
        }
        return props.getConsumerQueue();
    }

    private static String extractErrorMessage(MessageProperties props) {
        if (props == null) {
            return null;
        }
        Object exceptionMessage = props.getHeader("x-exception-message");
        if (exceptionMessage != null) {
            return String.valueOf(exceptionMessage);
        }
        Object deathReason = props.getHeader("x-first-death-reason");
        return deathReason != null ? String.valueOf(deathReason) : null;
    }
}

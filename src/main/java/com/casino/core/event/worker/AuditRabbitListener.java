package com.casino.core.event.worker;

import com.casino.core.event.GameResolvedEvent;
import com.casino.core.event.RabbitEventConfig;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * RabbitMQ listener adapter forwarding {@code casino.audit.queue} messages to {@link AuditWorkerService}.
 */
@Component
@ConditionalOnBean(ConnectionFactory.class)
@ConditionalOnProperty(
        name = "casino.events.rabbitmq.enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class AuditRabbitListener {

    private final AuditWorkerService auditWorkerService;

    public AuditRabbitListener(AuditWorkerService auditWorkerService) {
        this.auditWorkerService = auditWorkerService;
    }

    @RabbitListener(queues = RabbitEventConfig.AUDIT_QUEUE)
    public void onGameResolved(GameResolvedEvent event) {
        auditWorkerService.handleGameResolved(event);
    }
}

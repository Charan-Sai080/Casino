package com.casino.core.event.worker;

import com.casino.core.event.GameResolvedEvent;
import com.casino.core.event.RabbitEventConfig;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * RabbitMQ listener adapter forwarding {@code casino.stats.queue} messages to {@link StatsWorkerService}.
 */
@Component
@ConditionalOnBean(ConnectionFactory.class)
@ConditionalOnProperty(
        name = "casino.events.rabbitmq.enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class StatsRabbitListener {

    private final StatsWorkerService statsWorkerService;

    public StatsRabbitListener(StatsWorkerService statsWorkerService) {
        this.statsWorkerService = statsWorkerService;
    }

    @RabbitListener(queues = RabbitEventConfig.STATS_QUEUE)
    public void onGameResolved(GameResolvedEvent event) {
        statsWorkerService.handleGameResolved(event);
    }
}

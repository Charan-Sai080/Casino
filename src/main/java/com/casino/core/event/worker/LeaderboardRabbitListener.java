package com.casino.core.event.worker;

import com.casino.core.event.GameResolvedEvent;
import com.casino.core.event.RabbitEventConfig;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * RabbitMQ listener adapter forwarding {@code casino.leaderboard.queue} messages to {@link LeaderboardWorkerService}.
 */
@Component
@ConditionalOnBean(ConnectionFactory.class)
@ConditionalOnProperty(
        name = "casino.events.rabbitmq.enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class LeaderboardRabbitListener {

    private final LeaderboardWorkerService leaderboardWorkerService;

    public LeaderboardRabbitListener(LeaderboardWorkerService leaderboardWorkerService) {
        this.leaderboardWorkerService = leaderboardWorkerService;
    }

    @RabbitListener(queues = RabbitEventConfig.LEADERBOARD_QUEUE)
    public void onGameResolved(GameResolvedEvent event) {
        leaderboardWorkerService.handleGameResolved(event);
    }
}

package com.casino.core.event;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.config.RetryInterceptorBuilder;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.retry.RejectAndDontRequeueRecoverer;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Declares the RabbitMQ topic exchange, dead-letter exchange, worker queues,
 * DLQs, JSON message converter, and bounded exponential-backoff retry policy.
 */
@Configuration
@ConditionalOnBean(ConnectionFactory.class)
@ConditionalOnProperty(
        name = "casino.events.rabbitmq.enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class RabbitEventConfig {

    public static final String EVENTS_EXCHANGE = "casino.events.exchange";
    public static final String DLX_EXCHANGE = "casino.dlx.exchange";

    public static final String STATS_QUEUE = "casino.stats.queue";
    public static final String LEADERBOARD_QUEUE = "casino.leaderboard.queue";
    public static final String AUDIT_QUEUE = "casino.audit.queue";

    public static final String STATS_DLQ = "casino.stats.dlq";
    public static final String LEADERBOARD_DLQ = "casino.leaderboard.dlq";
    public static final String AUDIT_DLQ = "casino.audit.dlq";

    public static final String GAME_RESOLVED_ROUTING_PATTERN = "game.resolved.#";

    @Bean
    public TopicExchange casinoEventsExchange() {
        return new TopicExchange(EVENTS_EXCHANGE, true, false);
    }

    @Bean
    public DirectExchange casinoDlxExchange() {
        return new DirectExchange(DLX_EXCHANGE, true, false);
    }

    @Bean
    public Queue statsQueue() {
        return workerQueue(STATS_QUEUE, STATS_DLQ);
    }

    @Bean
    public Queue leaderboardQueue() {
        return workerQueue(LEADERBOARD_QUEUE, LEADERBOARD_DLQ);
    }

    @Bean
    public Queue auditQueue() {
        return workerQueue(AUDIT_QUEUE, AUDIT_DLQ);
    }

    @Bean
    public Queue statsDlq() {
        return QueueBuilder.durable(STATS_DLQ).build();
    }

    @Bean
    public Queue leaderboardDlq() {
        return QueueBuilder.durable(LEADERBOARD_DLQ).build();
    }

    @Bean
    public Queue auditDlq() {
        return QueueBuilder.durable(AUDIT_DLQ).build();
    }

    @Bean
    public Binding statsQueueBinding(Queue statsQueue, TopicExchange casinoEventsExchange) {
        return BindingBuilder.bind(statsQueue)
                .to(casinoEventsExchange)
                .with(GAME_RESOLVED_ROUTING_PATTERN);
    }

    @Bean
    public Binding leaderboardQueueBinding(Queue leaderboardQueue, TopicExchange casinoEventsExchange) {
        return BindingBuilder.bind(leaderboardQueue)
                .to(casinoEventsExchange)
                .with(GAME_RESOLVED_ROUTING_PATTERN);
    }

    @Bean
    public Binding auditQueueBinding(Queue auditQueue, TopicExchange casinoEventsExchange) {
        return BindingBuilder.bind(auditQueue)
                .to(casinoEventsExchange)
                .with(GAME_RESOLVED_ROUTING_PATTERN);
    }

    @Bean
    public Binding statsDlqBinding(Queue statsDlq, DirectExchange casinoDlxExchange) {
        return BindingBuilder.bind(statsDlq)
                .to(casinoDlxExchange)
                .with(STATS_DLQ);
    }

    @Bean
    public Binding leaderboardDlqBinding(Queue leaderboardDlq, DirectExchange casinoDlxExchange) {
        return BindingBuilder.bind(leaderboardDlq)
                .to(casinoDlxExchange)
                .with(LEADERBOARD_DLQ);
    }

    @Bean
    public Binding auditDlqBinding(Queue auditDlq, DirectExchange casinoDlxExchange) {
        return BindingBuilder.bind(auditDlq)
                .to(casinoDlxExchange)
                .with(AUDIT_DLQ);
    }

    @Bean
    public MessageConverter jackson2JsonMessageConverter(ObjectMapper objectMapper) {
        return new Jackson2JsonMessageConverter(objectMapper);
    }

    @Bean
    public SimpleRabbitListenerContainerFactory rabbitListenerContainerFactory(
            ConnectionFactory connectionFactory,
            MessageConverter jackson2JsonMessageConverter
    ) {
        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
        factory.setConnectionFactory(connectionFactory);
        factory.setMessageConverter(jackson2JsonMessageConverter);
        factory.setAdviceChain(
                RetryInterceptorBuilder.stateless()
                        .maxAttempts(3)
                        .backOffOptions(500, 2.0, 5000)
                        .recoverer(new RejectAndDontRequeueRecoverer())
                        .build()
        );
        return factory;
    }

    private static Queue workerQueue(String queueName, String dlqRoutingKey) {
        return QueueBuilder.durable(queueName)
                .deadLetterExchange(DLX_EXCHANGE)
                .deadLetterRoutingKey(dlqRoutingKey)
                .build();
    }
}

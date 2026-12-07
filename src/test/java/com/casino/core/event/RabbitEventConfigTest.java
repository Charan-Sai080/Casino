package com.casino.core.event;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RabbitEventConfigTest {

    private final RabbitEventConfig config = new RabbitEventConfig();

    @Test
    void declaresDurableTopicAndDeadLetterExchanges() {
        TopicExchange eventsExchange = config.casinoEventsExchange();
        assertEquals(RabbitEventConfig.EVENTS_EXCHANGE, eventsExchange.getName());
        assertTrue(eventsExchange.isDurable());
        assertFalse(eventsExchange.isAutoDelete());

        DirectExchange dlxExchange = config.casinoDlxExchange();
        assertEquals(RabbitEventConfig.DLX_EXCHANGE, dlxExchange.getName());
        assertTrue(dlxExchange.isDurable());
        assertFalse(dlxExchange.isAutoDelete());
    }

    @Test
    void declaresWorkerQueuesWithDlqArgumentsAndBindings() {
        TopicExchange eventsExchange = config.casinoEventsExchange();
        DirectExchange dlxExchange = config.casinoDlxExchange();

        Queue statsQueue = config.statsQueue();
        Queue leaderboardQueue = config.leaderboardQueue();
        Queue auditQueue = config.auditQueue();

        assertWorkerQueue(statsQueue, RabbitEventConfig.STATS_QUEUE, RabbitEventConfig.STATS_DLQ);
        assertWorkerQueue(leaderboardQueue, RabbitEventConfig.LEADERBOARD_QUEUE, RabbitEventConfig.LEADERBOARD_DLQ);
        assertWorkerQueue(auditQueue, RabbitEventConfig.AUDIT_QUEUE, RabbitEventConfig.AUDIT_DLQ);

        assertTopicBinding(config.statsQueueBinding(statsQueue, eventsExchange),
                RabbitEventConfig.STATS_QUEUE, RabbitEventConfig.EVENTS_EXCHANGE, RabbitEventConfig.GAME_RESOLVED_ROUTING_PATTERN);
        assertTopicBinding(config.leaderboardQueueBinding(leaderboardQueue, eventsExchange),
                RabbitEventConfig.LEADERBOARD_QUEUE, RabbitEventConfig.EVENTS_EXCHANGE, RabbitEventConfig.GAME_RESOLVED_ROUTING_PATTERN);
        assertTopicBinding(config.auditQueueBinding(auditQueue, eventsExchange),
                RabbitEventConfig.AUDIT_QUEUE, RabbitEventConfig.EVENTS_EXCHANGE, RabbitEventConfig.GAME_RESOLVED_ROUTING_PATTERN);

        Queue statsDlq = config.statsDlq();
        Queue leaderboardDlq = config.leaderboardDlq();
        Queue auditDlq = config.auditDlq();

        assertTrue(statsDlq.isDurable());
        assertTrue(leaderboardDlq.isDurable());
        assertTrue(auditDlq.isDurable());

        assertDlqBinding(config.statsDlqBinding(statsDlq, dlxExchange), RabbitEventConfig.STATS_DLQ);
        assertDlqBinding(config.leaderboardDlqBinding(leaderboardDlq, dlxExchange), RabbitEventConfig.LEADERBOARD_DLQ);
        assertDlqBinding(config.auditDlqBinding(auditDlq, dlxExchange), RabbitEventConfig.AUDIT_DLQ);
    }

    @Test
    void declaresJsonConverterAndRetryListenerFactory() {
        MessageConverter converter = config.jackson2JsonMessageConverter(JsonMapper.builder().findAndAddModules().build());
        assertInstanceOf(Jackson2JsonMessageConverter.class, converter);

        ConnectionFactory connectionFactory = (ConnectionFactory) Proxy.newProxyInstance(
                ConnectionFactory.class.getClassLoader(),
                new Class<?>[]{ConnectionFactory.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "StubConnectionFactory";
                    default -> null;
                }
        );

        SimpleRabbitListenerContainerFactory factory = config.rabbitListenerContainerFactory(connectionFactory, converter);
        assertNotNull(factory);
    }

    private static void assertWorkerQueue(Queue queue, String expectedName, String expectedDlq) {
        assertEquals(expectedName, queue.getName());
        assertTrue(queue.isDurable());
        assertEquals(RabbitEventConfig.DLX_EXCHANGE, queue.getArguments().get("x-dead-letter-exchange"));
        assertEquals(expectedDlq, queue.getArguments().get("x-dead-letter-routing-key"));
    }

    private static void assertTopicBinding(Binding binding, String queueName, String exchangeName, String routingKey) {
        assertEquals(queueName, binding.getDestination());
        assertEquals(Binding.DestinationType.QUEUE, binding.getDestinationType());
        assertEquals(exchangeName, binding.getExchange());
        assertEquals(routingKey, binding.getRoutingKey());
    }

    private static void assertDlqBinding(Binding binding, String dlqName) {
        assertEquals(dlqName, binding.getDestination());
        assertEquals(Binding.DestinationType.QUEUE, binding.getDestinationType());
        assertEquals(RabbitEventConfig.DLX_EXCHANGE, binding.getExchange());
        assertEquals(dlqName, binding.getRoutingKey());
    }
}

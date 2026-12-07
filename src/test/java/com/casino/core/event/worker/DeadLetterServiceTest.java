package com.casino.core.event.worker;

import com.casino.core.event.RabbitEventConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class DeadLetterServiceTest {

    private List<DeadLetterEvent> savedEvents;
    private DeadLetterService deadLetterService;
    private DeadLetterRabbitListener listener;

    @BeforeEach
    void setUp() {
        savedEvents = new ArrayList<>();
        DeadLetterEventRepository repository = (DeadLetterEventRepository) Proxy.newProxyInstance(
                DeadLetterEventRepository.class.getClassLoader(),
                new Class<?>[]{DeadLetterEventRepository.class},
                (proxy, method, args) -> {
                    if ("saveAndFlush".equals(method.getName())) {
                        DeadLetterEvent event = (DeadLetterEvent) args[0];
                        savedEvents.add(event);
                        return event;
                    }
                    throw new UnsupportedOperationException("Unexpected call: " + method.getName());
                }
        );

        deadLetterService = new DeadLetterService(repository);
        listener = new DeadLetterRabbitListener(deadLetterService);
    }

    @Test
    void recordDeadLetterTruncatesLongErrorMessageTo1024Chars() {
        String longError = "E".repeat(1500);

        DeadLetterEvent saved = deadLetterService.recordDeadLetter(
                RabbitEventConfig.STATS_QUEUE,
                "game.resolved.dice",
                "{\"eventId\":\"123\"}",
                longError
        );

        assertNotNull(saved.getId());
        assertEquals(RabbitEventConfig.STATS_QUEUE, saved.getOriginalQueue());
        assertEquals("game.resolved.dice", saved.getRoutingKey());
        assertEquals("{\"eventId\":\"123\"}", saved.getPayload());
        assertEquals(1024, saved.getErrorMessage().length());
        assertEquals(1, savedEvents.size());
    }

    @Test
    void listenerExtractsHeadersAndBodyFromDeadLetterMessage() {
        MessageProperties props = new MessageProperties();
        props.setConsumerQueue(RabbitEventConfig.AUDIT_DLQ);
        props.setReceivedRoutingKey("game.resolved.blackjack");
        props.setHeader("x-first-death-queue", RabbitEventConfig.AUDIT_QUEUE);
        props.setHeader("x-exception-message", "Database timeout after 3 retries");

        Message message = new Message("{\"roundId\":\"abc\"}".getBytes(StandardCharsets.UTF_8), props);

        listener.onDeadLetter(message);

        assertEquals(1, savedEvents.size());
        DeadLetterEvent recorded = savedEvents.get(0);
        assertEquals(RabbitEventConfig.AUDIT_QUEUE, recorded.getOriginalQueue());
        assertEquals("game.resolved.blackjack", recorded.getRoutingKey());
        assertEquals("{\"roundId\":\"abc\"}", recorded.getPayload());
        assertEquals("Database timeout after 3 retries", recorded.getErrorMessage());
    }

    @Test
    void listenerFallsBackToConsumerQueueWhenFirstDeathHeaderAbsent() {
        MessageProperties props = new MessageProperties();
        props.setConsumerQueue(RabbitEventConfig.LEADERBOARD_DLQ);
        props.setReceivedRoutingKey("game.resolved.dice");
        props.setHeader("x-first-death-reason", "rejected");

        Message message = new Message("{}".getBytes(StandardCharsets.UTF_8), props);

        listener.onDeadLetter(message);

        assertEquals(1, savedEvents.size());
        DeadLetterEvent recorded = savedEvents.get(0);
        assertEquals(RabbitEventConfig.LEADERBOARD_DLQ, recorded.getOriginalQueue());
        assertEquals("rejected", recorded.getErrorMessage());
    }
}

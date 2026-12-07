package com.casino.core.ws;

import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * Reusable STOMP event publisher wrapping {@link SimpMessagingTemplate} for private user queues
 * and public topic broadcasts.
 */
@Service
public class GameEventPublisher {

    private final SimpMessagingTemplate messagingTemplate;

    public GameEventPublisher(SimpMessagingTemplate messagingTemplate) {
        this.messagingTemplate = messagingTemplate;
    }

    public void sendToUser(UUID accountId, String destination, Object payload) {
        if (accountId == null) {
            throw new IllegalArgumentException("accountId must not be null");
        }
        if (destination == null || destination.isBlank()) {
            throw new IllegalArgumentException("destination must not be blank");
        }
        if (payload == null) {
            throw new IllegalArgumentException("payload must not be null");
        }
        messagingTemplate.convertAndSendToUser(accountId.toString(), destination, payload);
    }

    public void broadcast(String topic, Object payload) {
        if (topic == null || topic.isBlank()) {
            throw new IllegalArgumentException("topic must not be blank");
        }
        if (payload == null) {
            throw new IllegalArgumentException("payload must not be null");
        }
        messagingTemplate.convertAndSend(topic, payload);
    }
}

package com.casino.core.ws;

import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GameEventPublisherTest {

    @Test
    void sendToUserRoutesPayloadToUserDestination() {
        List<Message<?>> captured = new ArrayList<>();
        MessageChannel channel = (message, timeout) -> {
            captured.add(message);
            return true;
        };
        GameEventPublisher publisher = new GameEventPublisher(new SimpMessagingTemplate(channel));

        UUID accountId = UUID.randomUUID();
        Map<String, Object> payload = Map.of("roundId", "abc", "state", "PLAYER_TURN");
        publisher.sendToUser(accountId, "/queue/blackjack", payload);

        assertEquals(1, captured.size());
        Message<?> sent = captured.get(0);
        assertEquals(
                "/user/" + accountId + "/queue/blackjack",
                sent.getHeaders().get(SimpMessageHeaderAccessor.DESTINATION_HEADER)
        );
        assertEquals(payload, sent.getPayload());
    }

    @Test
    void broadcastRoutesPayloadToTopicDestination() {
        List<Message<?>> captured = new ArrayList<>();
        MessageChannel channel = (message, timeout) -> {
            captured.add(message);
            return true;
        };
        GameEventPublisher publisher = new GameEventPublisher(new SimpMessagingTemplate(channel));

        Map<String, Object> payload = Map.of("event", "JACKPOT", "amount", 5000);
        publisher.broadcast("/topic/announcements", payload);

        assertEquals(1, captured.size());
        Message<?> sent = captured.get(0);
        assertEquals(
                "/topic/announcements",
                sent.getHeaders().get(SimpMessageHeaderAccessor.DESTINATION_HEADER)
        );
        assertEquals(payload, sent.getPayload());
    }

    @Test
    void rejectsInvalidArguments() {
        MessageChannel noopChannel = (message, timeout) -> true;
        GameEventPublisher publisher = new GameEventPublisher(new SimpMessagingTemplate(noopChannel));
        UUID accountId = UUID.randomUUID();

        assertThrows(IllegalArgumentException.class, () -> publisher.sendToUser(null, "/queue/blackjack", "ok"));
        assertThrows(IllegalArgumentException.class, () -> publisher.sendToUser(accountId, null, "ok"));
        assertThrows(IllegalArgumentException.class, () -> publisher.sendToUser(accountId, "   ", "ok"));
        assertThrows(IllegalArgumentException.class, () -> publisher.sendToUser(accountId, "/queue/blackjack", null));

        assertThrows(IllegalArgumentException.class, () -> publisher.broadcast(null, "ok"));
        assertThrows(IllegalArgumentException.class, () -> publisher.broadcast("  ", "ok"));
        assertThrows(IllegalArgumentException.class, () -> publisher.broadcast("/topic/test", null));
    }
}

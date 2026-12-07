package com.casino.core.ws;

import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.security.Principal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WebSocketPresenceServiceTest {

    @Test
    void tracksMultipleSessionsPerAccountAndCleansUpOnDisconnect() {
        WebSocketPresenceService presenceService = new WebSocketPresenceService();
        UUID accountA = UUID.randomUUID();
        UUID accountB = UUID.randomUUID();

        presenceService.handleSessionConnected(connectedEvent(accountA.toString(), "tab-1"));
        presenceService.handleSessionConnected(connectedEvent(accountA.toString(), "tab-2"));
        presenceService.handleSessionConnected(connectedEvent(accountB.toString(), "tab-b1"));

        assertTrue(presenceService.isOnline(accountA));
        assertTrue(presenceService.isOnline(accountB));
        assertEquals(2, presenceService.getActiveSessionCount(accountA));
        assertEquals(1, presenceService.getActiveSessionCount(accountB));
        assertEquals(2, presenceService.getOnlineAccountCount());
        assertEquals(3, presenceService.getTotalActiveSessionCount());

        presenceService.handleSessionDisconnect(disconnectEvent(accountA.toString(), "tab-1"));
        assertTrue(presenceService.isOnline(accountA));
        assertEquals(1, presenceService.getActiveSessionCount(accountA));
        assertEquals(2, presenceService.getOnlineAccountCount());
        assertEquals(2, presenceService.getTotalActiveSessionCount());

        presenceService.handleSessionDisconnect(disconnectEvent(accountA.toString(), "tab-2"));
        assertFalse(presenceService.isOnline(accountA));
        assertEquals(0, presenceService.getActiveSessionCount(accountA));
        assertEquals(1, presenceService.getOnlineAccountCount());
        assertEquals(1, presenceService.getTotalActiveSessionCount());
    }

    @Test
    void duplicateDisconnectIsIdempotentAndDoesNotAffectOtherSessions() {
        WebSocketPresenceService presenceService = new WebSocketPresenceService();
        UUID accountId = UUID.randomUUID();

        presenceService.handleSessionConnected(connectedEvent(accountId.toString(), "sess-1"));
        presenceService.handleSessionDisconnect(disconnectEvent(accountId.toString(), "sess-1"));
        presenceService.handleSessionDisconnect(disconnectEvent(accountId.toString(), "sess-1"));
        presenceService.handleSessionDisconnect(disconnectEvent(accountId.toString(), "unknown-sess"));

        assertFalse(presenceService.isOnline(accountId));
        assertEquals(0, presenceService.getActiveSessionCount(accountId));
        assertEquals(0, presenceService.getOnlineAccountCount());
    }

    @Test
    void ignoresEventsWithMissingOrInvalidPrincipalOrSessionId() {
        WebSocketPresenceService presenceService = new WebSocketPresenceService();
        UUID accountId = UUID.randomUUID();

        presenceService.handleSessionConnected(connectedEvent(null, "sess-1"));
        presenceService.handleSessionConnected(connectedEvent("not-a-uuid", "sess-2"));
        presenceService.handleSessionConnected(connectedEvent(accountId.toString(), null));
        presenceService.handleSessionConnected(connectedEvent(accountId.toString(), "  "));

        presenceService.handleSessionDisconnect(disconnectEvent(null, "sess-1"));
        presenceService.handleSessionDisconnect(disconnectEvent("not-a-uuid", "sess-2"));
        presenceService.handleSessionDisconnect(disconnectEvent(accountId.toString(), "  "));
        presenceService.handleSessionConnected(null);
        presenceService.handleSessionDisconnect(null);

        assertFalse(presenceService.isOnline(accountId));
        assertFalse(presenceService.isOnline(null));
        assertEquals(0, presenceService.getActiveSessionCount(null));
        assertEquals(0, presenceService.getOnlineAccountCount());
    }

    @Test
    void fallsBackToEventUserAndSessionIdWhenAccessorFieldsAreNull() {
        WebSocketPresenceService presenceService = new WebSocketPresenceService();
        UUID accountId = UUID.randomUUID();

        SessionConnectedEvent connectedWithFallbackUser = new SessionConnectedEvent(
                new Object(),
                stompMessage(StompCommand.CONNECTED, null, "sess-fallback-1"),
                accountId::toString
        );
        presenceService.handleSessionConnected(connectedWithFallbackUser);

        assertTrue(presenceService.isOnline(accountId));
        assertEquals(1, presenceService.getActiveSessionCount(accountId));

        SessionDisconnectEvent disconnectWithFallbackFields = new SessionDisconnectEvent(
                new Object(),
                stompMessage(StompCommand.DISCONNECT, null, null),
                "sess-fallback-1",
                CloseStatus.NORMAL,
                accountId::toString
        );
        presenceService.handleSessionDisconnect(disconnectWithFallbackFields);

        assertFalse(presenceService.isOnline(accountId));
        assertEquals(0, presenceService.getActiveSessionCount(accountId));
        assertEquals(0, presenceService.getOnlineAccountCount());
    }

    private static SessionConnectedEvent connectedEvent(String principalName, String sessionId) {
        Principal principal = principalName != null ? () -> principalName : null;
        Message<byte[]> message = stompMessage(StompCommand.CONNECTED, principal, sessionId);
        return new SessionConnectedEvent(new Object(), message, principal);
    }

    private static SessionDisconnectEvent disconnectEvent(String principalName, String sessionId) {
        Principal principal = principalName != null ? () -> principalName : null;
        Message<byte[]> message = stompMessage(StompCommand.DISCONNECT, principal, sessionId);
        return new SessionDisconnectEvent(new Object(), message, sessionId, CloseStatus.NORMAL, principal);
    }

    private static Message<byte[]> stompMessage(StompCommand command, Principal principal, String sessionId) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        if (sessionId != null) {
            accessor.setSessionId(sessionId);
        }
        if (principal != null) {
            accessor.setUser(principal);
        }
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }
}

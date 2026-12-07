package com.casino.core.ws;

import com.casino.core.controller.SessionAccountHelper;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.security.Principal;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks active STOMP WebSocket sessions per authenticated account across tabs/connections.
 */
@Service
public class WebSocketPresenceService {

    private final ConcurrentHashMap<UUID, Set<String>> activeSessionsByAccount = new ConcurrentHashMap<>();

    @EventListener
    public void handleSessionConnected(SessionConnectedEvent event) {
        if (event == null) {
            return;
        }
        StompHeaderAccessor accessor = event.getMessage() != null
                ? StompHeaderAccessor.wrap(event.getMessage())
                : null;
        Principal user = accessor != null && accessor.getUser() != null
                ? accessor.getUser()
                : event.getUser();
        UUID accountId = extractAccountId(user);
        String sessionId = accessor != null ? accessor.getSessionId() : null;
        if (accountId == null || sessionId == null || sessionId.isBlank()) {
            return;
        }

        // Atomic per-key update prevents adding to a set concurrently evicted by disconnect cleanup.
        activeSessionsByAccount.compute(accountId, (ignored, sessions) -> {
            Set<String> target = sessions != null ? sessions : ConcurrentHashMap.newKeySet();
            target.add(sessionId);
            return target;
        });
    }

    @EventListener
    public void handleSessionDisconnect(SessionDisconnectEvent event) {
        if (event == null) {
            return;
        }
        StompHeaderAccessor accessor = event.getMessage() != null
                ? StompHeaderAccessor.wrap(event.getMessage())
                : null;
        Principal user = accessor != null && accessor.getUser() != null
                ? accessor.getUser()
                : event.getUser();
        UUID accountId = extractAccountId(user);
        String sessionId = accessor != null && accessor.getSessionId() != null
                ? accessor.getSessionId()
                : event.getSessionId();
        if (accountId == null || sessionId == null || sessionId.isBlank()) {
            return;
        }

        activeSessionsByAccount.computeIfPresent(accountId, (ignored, sessions) -> {
            sessions.remove(sessionId);
            return sessions.isEmpty() ? null : sessions;
        });
    }

    public boolean isOnline(UUID accountId) {
        if (accountId == null) {
            return false;
        }
        Set<String> sessions = activeSessionsByAccount.get(accountId);
        return sessions != null && !sessions.isEmpty();
    }

    public int getActiveSessionCount(UUID accountId) {
        if (accountId == null) {
            return 0;
        }
        Set<String> sessions = activeSessionsByAccount.get(accountId);
        return sessions != null ? sessions.size() : 0;
    }

    public int getOnlineAccountCount() {
        return activeSessionsByAccount.size();
    }

    public int getTotalActiveSessionCount() {
        int total = 0;
        for (Set<String> sessions : activeSessionsByAccount.values()) {
            total += sessions.size();
        }
        return total;
    }

    private static UUID extractAccountId(Principal user) {
        if (user == null) {
            return null;
        }
        return SessionAccountHelper.parseAccountId(user.getName());
    }
}

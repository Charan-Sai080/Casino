package com.casino.core.ws;

import com.casino.core.controller.SessionAccountHelper;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.util.Map;
import java.util.UUID;

/**
 * Authenticates WebSocket upgrade handshakes using the Redis-backed {@link HttpSession}
 * {@code account_id} attribute and propagates the parsed {@link UUID} into handshake attributes.
 */
@Component
public class SessionHandshakeInterceptor implements HandshakeInterceptor {

    public static final String ACCOUNT_ID_ATTRIBUTE = "accountId";
    private static final String SESSION_ACCOUNT_ID_KEY = "account_id";

    @Override
    public boolean beforeHandshake(
            ServerHttpRequest request,
            ServerHttpResponse response,
            WebSocketHandler wsHandler,
            Map<String, Object> attributes
    ) {
        if (!(request instanceof ServletServerHttpRequest servletRequest)) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }

        HttpSession session = servletRequest.getServletRequest().getSession(false);
        Object attr = session != null ? session.getAttribute(SESSION_ACCOUNT_ID_KEY) : null;
        UUID accountId = SessionAccountHelper.parseAccountId(attr != null ? attr.toString() : null);
        if (accountId == null) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }

        attributes.put(ACCOUNT_ID_ATTRIBUTE, accountId);
        return true;
    }

    @Override
    public void afterHandshake(
            ServerHttpRequest request,
            ServerHttpResponse response,
            WebSocketHandler wsHandler,
            Exception exception
    ) {
        // No post-handshake state needed.
    }
}

package com.casino.core.ws;

import com.casino.core.controller.SessionAccountHelper;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.support.DefaultHandshakeHandler;

import java.security.Principal;
import java.util.Map;
import java.util.UUID;

/**
 * Binds the authenticated {@code accountId} from WebSocket handshake attributes as the STOMP
 * session {@link Principal}, enabling {@code /user/queue/*} private routing.
 */
@Component
public class AccountPrincipalHandshakeHandler extends DefaultHandshakeHandler {

    @Override
    protected Principal determineUser(
            ServerHttpRequest request,
            WebSocketHandler wsHandler,
            Map<String, Object> attributes
    ) {
        if (attributes == null) {
            return null;
        }

        Object rawAccountId = attributes.get(SessionHandshakeInterceptor.ACCOUNT_ID_ATTRIBUTE);
        if (rawAccountId instanceof UUID uuid) {
            return () -> uuid.toString();
        }
        if (rawAccountId instanceof String accountIdStr) {
            UUID parsed = SessionAccountHelper.parseAccountId(accountIdStr);
            return parsed != null ? () -> parsed.toString() : null;
        }
        return null;
    }
}

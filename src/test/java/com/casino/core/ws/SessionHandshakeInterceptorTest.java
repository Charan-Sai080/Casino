package com.casino.core.ws;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpAsyncRequestControl;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.socket.WebSocketHandler;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.security.Principal;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionHandshakeInterceptorTest {

    private final SessionHandshakeInterceptor interceptor = new SessionHandshakeInterceptor();
    private final AccountPrincipalHandshakeHandler handshakeHandler = new AccountPrincipalHandshakeHandler();
    private final WebSocketHandler noopHandler = new NoopWebSocketHandler();

    @Test
    void beforeHandshakeRejectsMissingSessionWith401() {
        MockHttpServletRequest servletRequest = new MockHttpServletRequest();
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();
        Map<String, Object> attributes = new HashMap<>();

        boolean allowed = interceptor.beforeHandshake(
                new ServletServerHttpRequest(servletRequest),
                new ServletServerHttpResponse(servletResponse),
                noopHandler,
                attributes
        );

        assertFalse(allowed);
        assertEquals(HttpStatus.UNAUTHORIZED.value(), servletResponse.getStatus());
        assertTrue(attributes.isEmpty());
    }

    @Test
    void beforeHandshakeRejectsNonServletRequestWith401() {
        ServerHttpRequest nonServletRequest = new NonServletServerHttpRequest();
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();
        Map<String, Object> attributes = new HashMap<>();

        boolean allowed = interceptor.beforeHandshake(
                nonServletRequest,
                new ServletServerHttpResponse(servletResponse),
                noopHandler,
                attributes
        );

        assertFalse(allowed);
        assertEquals(HttpStatus.UNAUTHORIZED.value(), servletResponse.getStatus());
        assertTrue(attributes.isEmpty());
    }

    @Test
    void beforeHandshakeRejectsMissingOrInvalidAccountIdWith401() {
        for (Object invalidAttr : new Object[]{null, "", "   ", "not-a-uuid"}) {
            MockHttpServletRequest servletRequest = new MockHttpServletRequest();
            MockHttpSession session = new MockHttpSession();
            if (invalidAttr != null) {
                session.setAttribute("account_id", invalidAttr);
            }
            servletRequest.setSession(session);
            MockHttpServletResponse servletResponse = new MockHttpServletResponse();
            Map<String, Object> attributes = new HashMap<>();

            boolean allowed = interceptor.beforeHandshake(
                    new ServletServerHttpRequest(servletRequest),
                    new ServletServerHttpResponse(servletResponse),
                    noopHandler,
                    attributes
            );

            assertFalse(allowed);
            assertEquals(HttpStatus.UNAUTHORIZED.value(), servletResponse.getStatus());
            assertTrue(attributes.isEmpty());
        }
    }

    @Test
    void beforeHandshakeAcceptsValidSessionAndHandlerBindsPrincipal() {
        UUID accountId = UUID.randomUUID();
        MockHttpServletRequest servletRequest = new MockHttpServletRequest();
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("account_id", accountId.toString());
        servletRequest.setSession(session);
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();
        Map<String, Object> attributes = new HashMap<>();

        ServletServerHttpRequest request = new ServletServerHttpRequest(servletRequest);
        ServletServerHttpResponse response = new ServletServerHttpResponse(servletResponse);

        boolean allowed = interceptor.beforeHandshake(request, response, noopHandler, attributes);
        interceptor.afterHandshake(request, response, noopHandler, null);

        assertTrue(allowed);
        assertEquals(accountId, attributes.get("accountId"));

        Principal principal = handshakeHandler.determineUser(request, noopHandler, attributes);
        assertNotNull(principal);
        assertEquals(accountId.toString(), principal.getName());
    }

    @Test
    void handshakeHandlerSupportsStringUuidAndRejectsInvalidAttributes() {
        UUID accountId = UUID.randomUUID();
        ServletServerHttpRequest request = new ServletServerHttpRequest(new MockHttpServletRequest());

        Principal fromString = handshakeHandler.determineUser(
                request,
                noopHandler,
                Map.of("accountId", accountId.toString())
        );
        assertNotNull(fromString);
        assertEquals(accountId.toString(), fromString.getName());

        assertNull(handshakeHandler.determineUser(request, noopHandler, Map.of("accountId", "bad-uuid")));
        assertNull(handshakeHandler.determineUser(request, noopHandler, Map.of()));
        assertNull(handshakeHandler.determineUser(request, noopHandler, null));
    }

    private static final class NoopWebSocketHandler implements WebSocketHandler {
        @Override
        public void afterConnectionEstablished(org.springframework.web.socket.WebSocketSession session) {
        }

        @Override
        public void handleMessage(org.springframework.web.socket.WebSocketSession session,
                                  org.springframework.web.socket.WebSocketMessage<?> message) {
        }

        @Override
        public void handleTransportError(org.springframework.web.socket.WebSocketSession session, Throwable exception) {
        }

        @Override
        public void afterConnectionClosed(org.springframework.web.socket.WebSocketSession session,
                                          org.springframework.web.socket.CloseStatus closeStatus) {
        }

        @Override
        public boolean supportsPartialMessages() {
            return false;
        }
    }

    private static final class NonServletServerHttpRequest implements ServerHttpRequest {
        @Override
        public Principal getPrincipal() {
            return null;
        }

        @Override
        public InetSocketAddress getLocalAddress() {
            return new InetSocketAddress("localhost", 8080);
        }

        @Override
        public InetSocketAddress getRemoteAddress() {
            return new InetSocketAddress("localhost", 12345);
        }

        @Override
        public HttpHeaders getHeaders() {
            return new HttpHeaders();
        }

        @Override
        public HttpMethod getMethod() {
            return HttpMethod.GET;
        }

        @Override
        public URI getURI() {
            return URI.create("ws://localhost:8080/ws/casino");
        }

        @Override
        public InputStream getBody() {
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public ServerHttpAsyncRequestControl getAsyncRequestControl(ServerHttpResponse response) {
            throw new UnsupportedOperationException("Async request control not supported");
        }
    }
}

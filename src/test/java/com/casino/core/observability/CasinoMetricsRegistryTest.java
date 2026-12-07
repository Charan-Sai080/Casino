package com.casino.core.observability;

import com.casino.core.event.OutboxEventRepository;
import com.casino.core.event.OutboxStatus;
import com.casino.core.event.worker.DeadLetterEventRepository;
import com.casino.core.game.GameType;
import com.casino.core.ws.WebSocketPresenceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.web.socket.messaging.SessionConnectedEvent;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.security.Principal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CasinoMetricsRegistryTest {

    private WebSocketPresenceService presenceService;
    private CasinoMetricsRegistry registry;

    @BeforeEach
    void setUp() {
        presenceService = new WebSocketPresenceService();
        OutboxEventRepository outboxEventRepository = (OutboxEventRepository) Proxy.newProxyInstance(
                OutboxEventRepository.class.getClassLoader(),
                new Class<?>[]{OutboxEventRepository.class},
                (proxy, method, args) -> {
                    if ("countByStatus".equals(method.getName())) {
                        return switch ((OutboxStatus) args[0]) {
                            case PENDING -> 3L;
                            case SENT -> 42L;
                            case FAILED -> 1L;
                        };
                    }
                    return null;
                }
        );
        DeadLetterEventRepository dlqRepository = (DeadLetterEventRepository) Proxy.newProxyInstance(
                DeadLetterEventRepository.class.getClassLoader(),
                new Class<?>[]{DeadLetterEventRepository.class},
                (proxy, method, args) -> "count".equals(method.getName()) ? 2L : null
        );
        registry = new CasinoMetricsRegistry(presenceService, outboxEventRepository, dlqRepository);
    }

    @Test
    void normalizesUuidSegmentsAndStripsQueryString() {
        String raw = "/api/games/blackjack/rounds/550e8400-e29b-41d4-a716-446655440000/actions?foo=bar";
        assertEquals("/api/games/blackjack/rounds/{id}/actions", CasinoMetricsRegistry.normalizeUri(raw));
        assertEquals("/", CasinoMetricsRegistry.normalizeUri(null));
        assertEquals("/", CasinoMetricsRegistry.normalizeUri("   "));
    }

    @Test
    void recordsHttpRedBetRateLimitAndLiveGaugesInPrometheusFormat() {
        UUID onlineAccount = UUID.randomUUID();
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECTED);
        accessor.setSessionId("ws-1");
        Principal principal = onlineAccount::toString;
        accessor.setUser(principal);
        presenceService.handleSessionConnected(new SessionConnectedEvent(
                this,
                MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders()),
                principal
        ));

        registry.recordHttpRequest(
                "post",
                "/api/games/blackjack/rounds/550e8400-e29b-41d4-a716-446655440000/actions",
                200,
                250_000_000L
        );
        registry.recordHttpRequest("get", "/api/wallet/balance?currency=USD", 400, 50_000_000L);
        registry.recordBet(GameType.DICE, new BigDecimal("25.5000"), "WIN");
        registry.recordBet(GameType.BLACKJACK, new BigDecimal("100.0000"), "PLAYER_BLACKJACK");
        registry.recordRateLimitRejection("GAMEPLAY_WRITE");

        assertEquals(2L, registry.getTotalHttpRequests());
        assertEquals(1L, registry.getTotalRateLimitRejections());

        String text = registry.renderPrometheusText();

        assertTrue(text.contains("# TYPE casino_http_requests_total counter"));
        assertTrue(text.contains("casino_http_requests_total{method=\"POST\",uri=\"/api/games/blackjack/rounds/{id}/actions\",status=\"200\"} 1"));
        assertTrue(text.contains("casino_http_requests_total{method=\"GET\",uri=\"/api/wallet/balance\",status=\"400\"} 1"));
        assertTrue(text.contains("casino_http_request_duration_seconds_sum{method=\"POST\",uri=\"/api/games/blackjack/rounds/{id}/actions\"} 0.250000"));
        assertTrue(text.contains("casino_http_request_duration_seconds_count{method=\"POST\",uri=\"/api/games/blackjack/rounds/{id}/actions\"} 1"));
        assertTrue(text.contains("casino_bets_total{game=\"DICE\",outcome=\"WIN\"} 1"));
        assertTrue(text.contains("casino_bets_total{game=\"BLACKJACK\",outcome=\"PLAYER_BLACKJACK\"} 1"));
        assertTrue(text.contains("casino_bet_volume_total{game=\"DICE\"} 25.5000"));
        assertTrue(text.contains("casino_bet_volume_total{game=\"BLACKJACK\"} 100.0000"));
        assertTrue(text.contains("casino_rate_limit_rejected_total{tier=\"GAMEPLAY_WRITE\"} 1"));
        assertTrue(text.contains("casino_ws_online_accounts 1"));
        assertTrue(text.contains("casino_outbox_events{status=\"PENDING\"} 3"));
        assertTrue(text.contains("casino_outbox_events{status=\"SENT\"} 42"));
        assertTrue(text.contains("casino_outbox_events{status=\"FAILED\"} 1"));
        assertTrue(text.contains("casino_dlq_events_total 2"));
    }

    @Test
    void escapesLabelValuesSafely() {
        assertEquals("a\\\"b\\\\c\\nd", CasinoMetricsRegistry.escapeLabel("a\"b\\c\nd"));
    }
}

package com.casino.core.observability;

import com.casino.core.event.OutboxEventRepository;
import com.casino.core.event.worker.DeadLetterEventRepository;
import com.casino.core.ws.WebSocketPresenceService;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.Ordered;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.lang.reflect.Proxy;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MetricsFilterTest {

    private CasinoMetricsRegistry registry;
    private MetricsFilter filter;

    @BeforeEach
    void setUp() {
        OutboxEventRepository outboxRepo = (OutboxEventRepository) Proxy.newProxyInstance(
                OutboxEventRepository.class.getClassLoader(),
                new Class<?>[]{OutboxEventRepository.class},
                (proxy, method, args) -> "countByStatus".equals(method.getName()) ? 0L : null
        );
        DeadLetterEventRepository dlqRepo = (DeadLetterEventRepository) Proxy.newProxyInstance(
                DeadLetterEventRepository.class.getClassLoader(),
                new Class<?>[]{DeadLetterEventRepository.class},
                (proxy, method, args) -> "count".equals(method.getName()) ? 0L : null
        );
        registry = new CasinoMetricsRegistry(new WebSocketPresenceService(), outboxRepo, dlqRepo);
        filter = new MetricsFilter(registry);
    }

    @Test
    void orderIsHighestPrecedencePlusTwenty() {
        assertEquals(Ordered.HIGHEST_PRECEDENCE + 20, filter.getOrder());
    }

    @Test
    void recordsRequestMetricsOnSuccessAndException() throws Exception {
        MockHttpServletRequest okReq = new MockHttpServletRequest(
                "GET",
                "/api/games/blackjack/rounds/" + UUID.randomUUID()
        );
        MockHttpServletResponse okRes = new MockHttpServletResponse();
        okRes.setStatus(200);

        filter.doFilter(okReq, okRes, (req, res) -> ((MockHttpServletResponse) res).setStatus(200));

        MockHttpServletRequest errReq = new MockHttpServletRequest("POST", "/api/games/dice/bet");
        MockHttpServletResponse errRes = new MockHttpServletResponse();
        errRes.setStatus(500);

        assertThrows(ServletException.class, () ->
                filter.doFilter(errReq, errRes, (req, res) -> {
                    ((MockHttpServletResponse) res).setStatus(500);
                    throw new ServletException("failure");
                }));

        assertEquals(2L, registry.getTotalHttpRequests());
        String prom = registry.renderPrometheusText();
        assertTrue(prom.contains("casino_http_requests_total{method=\"GET\",uri=\"/api/games/blackjack/rounds/{id}\",status=\"200\"} 1"));
        assertTrue(prom.contains("casino_http_requests_total{method=\"POST\",uri=\"/api/games/dice/bet\",status=\"500\"} 1"));
    }
}

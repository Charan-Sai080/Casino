package com.casino.core.observability;

import com.casino.core.event.OutboxEventRepository;
import com.casino.core.event.OutboxStatus;
import com.casino.core.event.worker.DeadLetterEventRepository;
import com.casino.core.ws.WebSocketPresenceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.lang.reflect.Proxy;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class MetricsControllerTest {

    private MockMvc mockMvc;
    private CasinoMetricsRegistry registry;

    @BeforeEach
    void setUp() {
        OutboxEventRepository outboxRepo = (OutboxEventRepository) Proxy.newProxyInstance(
                OutboxEventRepository.class.getClassLoader(),
                new Class<?>[]{OutboxEventRepository.class},
                (proxy, method, args) -> "countByStatus".equals(method.getName())
                        && args[0] == OutboxStatus.PENDING ? 5L : 0L
        );
        DeadLetterEventRepository dlqRepo = (DeadLetterEventRepository) Proxy.newProxyInstance(
                DeadLetterEventRepository.class.getClassLoader(),
                new Class<?>[]{DeadLetterEventRepository.class},
                (proxy, method, args) -> "count".equals(method.getName()) ? 1L : null
        );
        registry = new CasinoMetricsRegistry(new WebSocketPresenceService(), outboxRepo, dlqRepo);
        mockMvc = MockMvcBuilders.standaloneSetup(new MetricsController(registry)).build();
    }

    @Test
    void prometheusEndpointReturnsVersion004TextAndMetrics() throws Exception {
        registry.recordHttpRequest("GET", "/api/stats/summary", 200, 10_000_000L);

        mockMvc.perform(get("/api/metrics/prometheus"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("text/plain; version=0.0.4; charset=utf-8"))
                .andExpect(content().string(containsString("casino_http_requests_total{method=\"GET\",uri=\"/api/stats/summary\",status=\"200\"} 1")))
                .andExpect(content().string(containsString("casino_outbox_events{status=\"PENDING\"} 5")))
                .andExpect(content().string(containsString("casino_dlq_events_total 1")));
    }
}

package com.casino.core.observability;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CorrelationIdFilterTest {

    private final CorrelationIdFilter filter = new CorrelationIdFilter();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void orderIsHighestPrecedencePlusTen() {
        assertEquals(Ordered.HIGHEST_PRECEDENCE + 10, filter.getOrder());
    }

    @Test
    void propagatesValidCorrelationIdAndSessionAccountId() throws Exception {
        UUID accountId = UUID.randomUUID();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/wallet/balance");
        request.addHeader("X-Correlation-ID", "trace-abc_123:45.6");
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("account_id", accountId.toString());
        request.setSession(session);
        MockHttpServletResponse response = new MockHttpServletResponse();

        AtomicReference<String> seenCorrelationId = new AtomicReference<>();
        AtomicReference<String> seenAccountId = new AtomicReference<>();

        FilterChain chain = (req, res) -> {
            seenCorrelationId.set(MDC.get(CorrelationIdFilter.MDC_CORRELATION_ID));
            seenAccountId.set(MDC.get(CorrelationIdFilter.MDC_ACCOUNT_ID));
        };

        filter.doFilter(request, response, chain);

        assertEquals("trace-abc_123:45.6", seenCorrelationId.get());
        assertEquals(accountId.toString(), seenAccountId.get());
        assertEquals("trace-abc_123:45.6", response.getHeader("X-Correlation-ID"));
        assertNull(MDC.get(CorrelationIdFilter.MDC_CORRELATION_ID));
        assertNull(MDC.get(CorrelationIdFilter.MDC_ACCOUNT_ID));
    }

    @Test
    void fallsBackToRequestIdWhenCorrelationIdMissing() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/stats");
        request.addHeader("X-Request-ID", "req-9988");
        MockHttpServletResponse response = new MockHttpServletResponse();

        AtomicReference<String> seenCorrelationId = new AtomicReference<>();
        AtomicReference<String> seenAccountId = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> {
            seenCorrelationId.set(MDC.get(CorrelationIdFilter.MDC_CORRELATION_ID));
            seenAccountId.set(MDC.get(CorrelationIdFilter.MDC_ACCOUNT_ID));
        });

        assertEquals("req-9988", seenCorrelationId.get());
        assertEquals("anon", seenAccountId.get());
        assertEquals("req-9988", response.getHeader("X-Correlation-ID"));
    }

    @Test
    void rejectsLogInjectionAndGeneratesUuidFallback() throws Exception {
        String malicious = "corr-1\r\nFAKE_LOG_ENTRY";
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/games/dice/bet");
        request.addHeader("X-Correlation-ID", malicious);
        MockHttpServletResponse response = new MockHttpServletResponse();

        AtomicReference<String> seenCorrelationId = new AtomicReference<>();
        filter.doFilter(request, response, (req, res) ->
                seenCorrelationId.set(MDC.get(CorrelationIdFilter.MDC_CORRELATION_ID)));

        assertNotNull(seenCorrelationId.get());
        assertNotEquals(malicious, seenCorrelationId.get());
        assertEquals(seenCorrelationId.get(), response.getHeader("X-Correlation-ID"));
        UUID parsed = UUID.fromString(seenCorrelationId.get());
        assertNotNull(parsed);
    }

    @Test
    void rejectsTooLongOrUnsafeCharactersAndDefaultsInvalidSessionToAnon() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/wallet/balance");
        request.addHeader("X-Correlation-ID", "a".repeat(65));
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("account_id", "not-a-uuid");
        request.setSession(session);
        MockHttpServletResponse response = new MockHttpServletResponse();

        AtomicReference<String> seenCorrelationId = new AtomicReference<>();
        AtomicReference<String> seenAccountId = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> {
            seenCorrelationId.set(MDC.get(CorrelationIdFilter.MDC_CORRELATION_ID));
            seenAccountId.set(MDC.get(CorrelationIdFilter.MDC_ACCOUNT_ID));
        });

        assertNotNull(UUID.fromString(seenCorrelationId.get()));
        assertEquals("anon", seenAccountId.get());
    }

    @Test
    void clearsMdcEvenWhenFilterChainThrows() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/boom");
        request.addHeader("X-Correlation-ID", "corr-boom");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThrows(ServletException.class, () ->
                filter.doFilter(request, response, (req, res) -> {
                    assertTrue("corr-boom".equals(MDC.get(CorrelationIdFilter.MDC_CORRELATION_ID)));
                    throw new ServletException("boom");
                }));

        assertNull(MDC.get(CorrelationIdFilter.MDC_CORRELATION_ID));
        assertNull(MDC.get(CorrelationIdFilter.MDC_ACCOUNT_ID));
    }
}

package com.casino.core.observability;

import com.casino.core.controller.SessionAccountHelper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Assigns and propagates a sanitized correlation ID and session account ID into SLF4J MDC
 * for the duration of each HTTP request.
 */
@Component
public class CorrelationIdFilter extends OncePerRequestFilter implements Ordered {

    public static final String CORRELATION_ID_HEADER = "X-Correlation-ID";
    public static final String REQUEST_ID_HEADER = "X-Request-ID";
    public static final String MDC_CORRELATION_ID = "correlationId";
    public static final String MDC_ACCOUNT_ID = "accountId";
    public static final int MAX_CORRELATION_ID_LENGTH = 64;

    private static final Pattern SAFE_CORRELATION_ID_PATTERN = Pattern.compile("^[A-Za-z0-9._:-]{1,64}$");

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String correlationId = resolveCorrelationId(request);
        String accountIdLabel = resolveAccountIdLabel(request);

        MDC.put(MDC_CORRELATION_ID, correlationId);
        MDC.put(MDC_ACCOUNT_ID, accountIdLabel);
        response.setHeader(CORRELATION_ID_HEADER, correlationId);

        try {
            filterChain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_CORRELATION_ID);
            MDC.remove(MDC_ACCOUNT_ID);
        }
    }

    static String resolveCorrelationId(HttpServletRequest request) {
        String candidate = request.getHeader(CORRELATION_ID_HEADER);
        if (candidate == null || candidate.isBlank()) {
            candidate = request.getHeader(REQUEST_ID_HEADER);
        }
        return sanitizeCorrelationId(candidate);
    }

    static String sanitizeCorrelationId(String raw) {
        if (raw == null || raw.isBlank()) {
            return UUID.randomUUID().toString();
        }
        if (raw.indexOf('\r') >= 0 || raw.indexOf('\n') >= 0) {
            return UUID.randomUUID().toString();
        }
        String trimmed = raw.trim();
        if (trimmed.length() > MAX_CORRELATION_ID_LENGTH || !SAFE_CORRELATION_ID_PATTERN.matcher(trimmed).matches()) {
            return UUID.randomUUID().toString();
        }
        return trimmed;
    }

    private static String resolveAccountIdLabel(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null) {
            return "anon";
        }
        Object attr = session.getAttribute("account_id");
        if (attr == null) {
            return "anon";
        }
        UUID parsed = SessionAccountHelper.parseAccountId(attr.toString());
        return parsed != null ? parsed.toString() : "anon";
    }
}

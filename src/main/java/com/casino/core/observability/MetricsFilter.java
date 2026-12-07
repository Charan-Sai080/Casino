package com.casino.core.observability;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Records HTTP request count and duration metrics into {@link CasinoMetricsRegistry}.
 */
@Component
public class MetricsFilter extends OncePerRequestFilter implements Ordered {

    private final CasinoMetricsRegistry casinoMetricsRegistry;

    public MetricsFilter(CasinoMetricsRegistry casinoMetricsRegistry) {
        this.casinoMetricsRegistry = casinoMetricsRegistry;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 20;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        long startNanos = System.nanoTime();
        try {
            filterChain.doFilter(request, response);
        } finally {
            long elapsedNanos = System.nanoTime() - startNanos;
            casinoMetricsRegistry.recordHttpRequest(
                    request.getMethod(),
                    request.getRequestURI(),
                    response.getStatus(),
                    elapsedNanos
            );
        }
    }
}

package com.casino.core.observability;

import com.casino.core.controller.SessionAccountHelper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * Enforces tiered Redis-backed rate limits across {@code /api/**} endpoints,
 * emitting {@code X-RateLimit-*} headers and {@code 429 Too Many Requests} on exhaustion.
 */
@Component
@ConditionalOnProperty(name = "casino.rate-limit.enabled", havingValue = "true", matchIfMissing = true)
public class RateLimitFilter extends OncePerRequestFilter implements Ordered {

    public static final String RATE_LIMIT_LIMIT_HEADER = "X-RateLimit-Limit";
    public static final String RATE_LIMIT_REMAINING_HEADER = "X-RateLimit-Remaining";
    public static final String RETRY_AFTER_HEADER = "Retry-After";
    private static final int MAX_IP_LENGTH = 64;

    private final RedisRateLimiterService redisRateLimiterService;
    private final CasinoMetricsRegistry casinoMetricsRegistry;

    public RateLimitFilter(RedisRateLimiterService redisRateLimiterService,
                           CasinoMetricsRegistry casinoMetricsRegistry) {
        this.redisRateLimiterService = redisRateLimiterService;
        this.casinoMetricsRegistry = casinoMetricsRegistry;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 30;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null || !uri.startsWith("/api/")) {
            return true;
        }
        return uri.equals("/api/metrics") || uri.startsWith("/api/metrics/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        RateLimitTier tier = classifyTier(request.getMethod(), request.getRequestURI());
        String identity = resolveIdentity(request);

        RateLimitDecision decision = redisRateLimiterService.checkAllowed(tier, identity);
        response.setHeader(RATE_LIMIT_LIMIT_HEADER, String.valueOf(decision.limit()));
        response.setHeader(RATE_LIMIT_REMAINING_HEADER, String.valueOf(decision.remaining()));

        if (!decision.allowed()) {
            casinoMetricsRegistry.recordRateLimitRejection(tier.name());
            response.setHeader(RETRY_AFTER_HEADER, String.valueOf(decision.retryAfterSeconds()));
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            response.setContentType("application/json");
            response.getWriter().write("{\"error\":\"Rate limit exceeded. Please retry later.\"}");
            return;
        }

        filterChain.doFilter(request, response);
    }

    static RateLimitTier classifyTier(String method, String uri) {
        if ("POST".equalsIgnoreCase(method) && isGameplayWritePath(uri)) {
            return RateLimitTier.GAMEPLAY_WRITE;
        }
        if (uri != null && (uri.equals("/api/admin") || uri.startsWith("/api/admin/"))) {
            return RateLimitTier.ADMIN;
        }
        return RateLimitTier.STANDARD;
    }

    private static boolean isGameplayWritePath(String uri) {
        if (uri == null) {
            return false;
        }
        return uri.equals("/api/wallet")
                || uri.startsWith("/api/wallet/")
                || uri.equals("/api/games")
                || uri.startsWith("/api/games/");
    }

    static String resolveIdentity(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            Object attr = session.getAttribute("account_id");
            if (attr != null) {
                UUID accountId = SessionAccountHelper.parseAccountId(attr.toString());
                if (accountId != null) {
                    return "acct:" + accountId;
                }
            }
        }

        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            int commaIdx = xff.indexOf(',');
            String firstToken = (commaIdx >= 0 ? xff.substring(0, commaIdx) : xff).trim();
            String sanitized = sanitizeIpToken(firstToken);
            if (!sanitized.isEmpty()) {
                return "ip:" + sanitized;
            }
        }

        String remoteAddr = sanitizeIpToken(request.getRemoteAddr());
        return "ip:" + (remoteAddr.isEmpty() ? "unknown" : remoteAddr);
    }

    private static String sanitizeIpToken(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), MAX_IP_LENGTH));
        for (int i = 0; i < raw.length() && sb.length() < MAX_IP_LENGTH; i++) {
            char c = raw.charAt(i);
            if ((c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '.'
                    || c == ':'
                    || c == '_'
                    || c == '-') {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}

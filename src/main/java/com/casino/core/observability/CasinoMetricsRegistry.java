package com.casino.core.observability;

import com.casino.core.event.OutboxEventRepository;
import com.casino.core.event.OutboxStatus;
import com.casino.core.event.worker.DeadLetterEventRepository;
import com.casino.core.game.GameType;
import com.casino.core.ws.WebSocketPresenceService;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.DoubleAdder;
import java.util.concurrent.atomic.LongAdder;
import java.util.regex.Pattern;

/**
 * Thread-safe in-memory Prometheus metrics registry for HTTP RED metrics, gameplay bet volume,
 * rate-limit rejections, and live WebSocket/Outbox/DLQ gauges.
 */
@Service
public class CasinoMetricsRegistry {

    private static final Pattern UUID_SEGMENT_PATTERN = Pattern.compile(
            "(?<=^|/)[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}(?=/|$)"
    );

    private final WebSocketPresenceService webSocketPresenceService;
    private final OutboxEventRepository outboxEventRepository;
    private final DeadLetterEventRepository deadLetterEventRepository;

    private final ConcurrentHashMap<HttpMetricKey, LongAdder> httpRequestsTotal = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<HttpRouteKey, DoubleAdder> httpRequestDurationSecondsSum = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<HttpRouteKey, LongAdder> httpRequestDurationSecondsCount = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<BetMetricKey, LongAdder> betsTotal = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, DoubleAdder> betVolumeTotal = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, LongAdder> rateLimitRejectedTotal = new ConcurrentHashMap<>();

    private final LongAdder totalHttpRequests = new LongAdder();
    private final LongAdder totalRateLimitRejections = new LongAdder();

    public CasinoMetricsRegistry(WebSocketPresenceService webSocketPresenceService,
                                 OutboxEventRepository outboxEventRepository,
                                 DeadLetterEventRepository deadLetterEventRepository) {
        this.webSocketPresenceService = webSocketPresenceService;
        this.outboxEventRepository = outboxEventRepository;
        this.deadLetterEventRepository = deadLetterEventRepository;
    }

    public void recordHttpRequest(String method, String rawUri, int status, long durationNanos) {
        String normalizedMethod = normalizeLabel(method, "UNKNOWN").toUpperCase(Locale.ROOT);
        String normalizedUri = normalizeUri(rawUri);
        String statusStr = String.valueOf(status);

        httpRequestsTotal
                .computeIfAbsent(new HttpMetricKey(normalizedMethod, normalizedUri, statusStr), ignored -> new LongAdder())
                .increment();
        totalHttpRequests.increment();

        HttpRouteKey routeKey = new HttpRouteKey(normalizedMethod, normalizedUri);
        double durationSeconds = Math.max(0L, durationNanos) / 1_000_000_000.0d;
        httpRequestDurationSecondsSum
                .computeIfAbsent(routeKey, ignored -> new DoubleAdder())
                .add(durationSeconds);
        httpRequestDurationSecondsCount
                .computeIfAbsent(routeKey, ignored -> new LongAdder())
                .increment();
    }

    public void recordBet(GameType gameType, BigDecimal betAmount, String outcome) {
        String game = gameType != null ? gameType.name() : "UNKNOWN";
        String outcomeLabel = normalizeLabel(outcome, "UNKNOWN");
        double amount = betAmount != null ? betAmount.doubleValue() : 0.0d;

        betsTotal
                .computeIfAbsent(new BetMetricKey(game, outcomeLabel), ignored -> new LongAdder())
                .increment();
        betVolumeTotal
                .computeIfAbsent(game, ignored -> new DoubleAdder())
                .add(amount);
    }

    public void recordRateLimitRejection(String tier) {
        String tierLabel = normalizeLabel(tier, "UNKNOWN");
        rateLimitRejectedTotal
                .computeIfAbsent(tierLabel, ignored -> new LongAdder())
                .increment();
        totalRateLimitRejections.increment();
    }

    public long getTotalHttpRequests() {
        return totalHttpRequests.sum();
    }

    public long getTotalRateLimitRejections() {
        return totalRateLimitRejections.sum();
    }

    public String renderPrometheusText() {
        StringBuilder sb = new StringBuilder(2048);

        sb.append("# HELP casino_http_requests_total Total number of HTTP requests processed.\n");
        sb.append("# TYPE casino_http_requests_total counter\n");
        httpRequestsTotal.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(
                        Comparator.comparing(HttpMetricKey::method)
                                .thenComparing(HttpMetricKey::uri)
                                .thenComparing(HttpMetricKey::status)
                ))
                .forEach(entry -> sb.append("casino_http_requests_total{method=\"")
                        .append(escapeLabel(entry.getKey().method()))
                        .append("\",uri=\"")
                        .append(escapeLabel(entry.getKey().uri()))
                        .append("\",status=\"")
                        .append(escapeLabel(entry.getKey().status()))
                        .append("\"} ")
                        .append(entry.getValue().sum())
                        .append('\n'));

        sb.append("# HELP casino_http_request_duration_seconds_sum Total time spent handling HTTP requests in seconds.\n");
        sb.append("# TYPE casino_http_request_duration_seconds_sum counter\n");
        httpRequestDurationSecondsSum.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(
                        Comparator.comparing(HttpRouteKey::method)
                                .thenComparing(HttpRouteKey::uri)
                ))
                .forEach(entry -> sb.append("casino_http_request_duration_seconds_sum{method=\"")
                        .append(escapeLabel(entry.getKey().method()))
                        .append("\",uri=\"")
                        .append(escapeLabel(entry.getKey().uri()))
                        .append("\"} ")
                        .append(String.format(Locale.ROOT, "%.6f", entry.getValue().sum()))
                        .append('\n'));

        sb.append("# HELP casino_http_request_duration_seconds_count Total number of timed HTTP requests.\n");
        sb.append("# TYPE casino_http_request_duration_seconds_count counter\n");
        httpRequestDurationSecondsCount.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(
                        Comparator.comparing(HttpRouteKey::method)
                                .thenComparing(HttpRouteKey::uri)
                ))
                .forEach(entry -> sb.append("casino_http_request_duration_seconds_count{method=\"")
                        .append(escapeLabel(entry.getKey().method()))
                        .append("\",uri=\"")
                        .append(escapeLabel(entry.getKey().uri()))
                        .append("\"} ")
                        .append(entry.getValue().sum())
                        .append('\n'));

        sb.append("# HELP casino_bets_total Total number of settled game bets.\n");
        sb.append("# TYPE casino_bets_total counter\n");
        betsTotal.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(
                        Comparator.comparing(BetMetricKey::game)
                                .thenComparing(BetMetricKey::outcome)
                ))
                .forEach(entry -> sb.append("casino_bets_total{game=\"")
                        .append(escapeLabel(entry.getKey().game()))
                        .append("\",outcome=\"")
                        .append(escapeLabel(entry.getKey().outcome()))
                        .append("\"} ")
                        .append(entry.getValue().sum())
                        .append('\n'));

        sb.append("# HELP casino_bet_volume_total Total wagered amount across settled game bets.\n");
        sb.append("# TYPE casino_bet_volume_total counter\n");
        betVolumeTotal.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> sb.append("casino_bet_volume_total{game=\"")
                        .append(escapeLabel(entry.getKey()))
                        .append("\"} ")
                        .append(String.format(Locale.ROOT, "%.4f", entry.getValue().sum()))
                        .append('\n'));

        sb.append("# HELP casino_rate_limit_rejected_total Total number of HTTP requests rejected by rate limiting.\n");
        sb.append("# TYPE casino_rate_limit_rejected_total counter\n");
        rateLimitRejectedTotal.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> sb.append("casino_rate_limit_rejected_total{tier=\"")
                        .append(escapeLabel(entry.getKey()))
                        .append("\"} ")
                        .append(entry.getValue().sum())
                        .append('\n'));

        sb.append("# HELP casino_ws_online_accounts Number of distinct accounts with active WebSocket sessions.\n");
        sb.append("# TYPE casino_ws_online_accounts gauge\n");
        sb.append("casino_ws_online_accounts ")
                .append(webSocketPresenceService.getOnlineAccountCount())
                .append('\n');

        sb.append("# HELP casino_outbox_events Current number of outbox events by status.\n");
        sb.append("# TYPE casino_outbox_events gauge\n");
        for (OutboxStatus status : OutboxStatus.values()) {
            sb.append("casino_outbox_events{status=\"")
                    .append(escapeLabel(status.name()))
                    .append("\"} ")
                    .append(outboxEventRepository.countByStatus(status))
                    .append('\n');
        }

        sb.append("# HELP casino_dlq_events_total Current number of captured dead-letter events.\n");
        sb.append("# TYPE casino_dlq_events_total gauge\n");
        sb.append("casino_dlq_events_total ")
                .append(deadLetterEventRepository.count())
                .append('\n');

        return sb.toString();
    }

    public static String normalizeUri(String rawUri) {
        if (rawUri == null || rawUri.isBlank()) {
            return "/";
        }
        int queryIdx = rawUri.indexOf('?');
        String path = queryIdx >= 0 ? rawUri.substring(0, queryIdx) : rawUri;
        if (path.isBlank()) {
            return "/";
        }
        return UUID_SEGMENT_PATTERN.matcher(path).replaceAll("{id}");
    }

    static String escapeLabel(String value) {
        if (value == null) {
            return "";
        }
        return value
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n");
    }

    private static String normalizeLabel(String value, String fallback) {
        return (value == null || value.isBlank()) ? fallback : value.trim();
    }

    private record HttpMetricKey(String method, String uri, String status) {
    }

    private record HttpRouteKey(String method, String uri) {
    }

    private record BetMetricKey(String game, String outcome) {
    }
}

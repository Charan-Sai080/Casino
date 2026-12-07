package com.casino.core.admin;

import com.casino.core.event.OutboxEvent;
import com.casino.core.event.OutboxEventRepository;
import com.casino.core.event.OutboxRelayService;
import com.casino.core.event.OutboxStatus;
import com.casino.core.event.worker.DeadLetterEventRepository;
import com.casino.core.event.worker.dto.DeadLetterEventDto;
import com.casino.core.observability.CasinoMetricsRegistry;
import com.casino.core.repository.AccountRepository;
import com.casino.core.ws.WebSocketPresenceService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.connection.RedisConnectionCommands;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.List;

/**
 * Secured administrative endpoints for operational health, dead-letter inspection,
 * and failed outbox recovery.
 */
@RestController
@RequestMapping("/api/admin")
public class AdminDashboardController {

    private static final int MAX_PAGE_SIZE = 100;

    private final AccountRepository accountRepository;
    private final StringRedisTemplate redisTemplate;
    private final WebSocketPresenceService webSocketPresenceService;
    private final OutboxEventRepository outboxEventRepository;
    private final OutboxRelayService outboxRelayService;
    private final DeadLetterEventRepository deadLetterEventRepository;
    private final CasinoMetricsRegistry casinoMetricsRegistry;
    private final TransactionTemplate transactionTemplate;
    private final String adminApiKey;

    public AdminDashboardController(
            AccountRepository accountRepository,
            StringRedisTemplate redisTemplate,
            WebSocketPresenceService webSocketPresenceService,
            OutboxEventRepository outboxEventRepository,
            OutboxRelayService outboxRelayService,
            DeadLetterEventRepository deadLetterEventRepository,
            CasinoMetricsRegistry casinoMetricsRegistry,
            PlatformTransactionManager transactionManager,
            @Value("${casino.admin.api-key:casinocore-admin-dev}") String adminApiKey
    ) {
        this.accountRepository = accountRepository;
        this.redisTemplate = redisTemplate;
        this.webSocketPresenceService = webSocketPresenceService;
        this.outboxEventRepository = outboxEventRepository;
        this.outboxRelayService = outboxRelayService;
        this.deadLetterEventRepository = deadLetterEventRepository;
        this.casinoMetricsRegistry = casinoMetricsRegistry;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.adminApiKey = adminApiKey;
    }

    @GetMapping("/overview")
    public ResponseEntity<AdminOverviewResponse> getOverview(
            @RequestHeader(value = "X-Admin-Key", required = false) String adminKey
    ) {
        if (!isAuthorized(adminKey)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        boolean dbUp;
        long totalAccounts;
        try {
            totalAccounts = accountRepository.count();
            dbUp = true;
        } catch (RuntimeException ex) {
            dbUp = false;
            totalAccounts = 0L;
        }

        boolean redisUp;
        try {
            String pong = redisTemplate.execute((RedisCallback<String>) RedisConnectionCommands::ping);
            redisUp = "PONG".equalsIgnoreCase(pong);
        } catch (RuntimeException ex) {
            redisUp = false;
        }

        long outboxPending = 0L;
        long outboxSent = 0L;
        long outboxFailed = 0L;
        long dlqCount = 0L;
        if (dbUp) {
            try {
                outboxPending = outboxEventRepository.countByStatus(OutboxStatus.PENDING);
                outboxSent = outboxEventRepository.countByStatus(OutboxStatus.SENT);
                outboxFailed = outboxEventRepository.countByStatus(OutboxStatus.FAILED);
                dlqCount = deadLetterEventRepository.count();
            } catch (RuntimeException ex) {
                dbUp = false;
            }
        }

        AdminOverviewResponse response = new AdminOverviewResponse(
                dbUp,
                redisUp,
                webSocketPresenceService.getOnlineAccountCount(),
                webSocketPresenceService.getTotalActiveSessionCount(),
                outboxPending,
                outboxSent,
                outboxFailed,
                dlqCount,
                totalAccounts,
                casinoMetricsRegistry.getTotalHttpRequests(),
                casinoMetricsRegistry.getTotalRateLimitRejections(),
                Instant.now()
        );
        return ResponseEntity.ok(response);
    }

    @GetMapping("/dlq")
    public ResponseEntity<Page<DeadLetterEventDto>> getDlqEvents(
            @RequestHeader(value = "X-Admin-Key", required = false) String adminKey,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        if (!isAuthorized(adminKey)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        validatePagination(page, size);

        Page<DeadLetterEventDto> result = deadLetterEventRepository
                .findAllByOrderByReceivedAtDesc(PageRequest.of(page, size))
                .map(DeadLetterEventDto::from);
        return ResponseEntity.ok(result);
    }

    @PostMapping("/outbox/retry-failed")
    public ResponseEntity<OutboxRetryResponse> retryFailedOutbox(
            @RequestHeader(value = "X-Admin-Key", required = false) String adminKey
    ) {
        if (!isAuthorized(adminKey)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        Integer requeuedCount = transactionTemplate.execute(status -> {
            List<OutboxEvent> failedEvents = outboxEventRepository.findByStatus(OutboxStatus.FAILED);
            if (failedEvents == null || failedEvents.isEmpty()) {
                return 0;
            }
            Instant now = Instant.now();
            for (OutboxEvent event : failedEvents) {
                event.setStatus(OutboxStatus.PENDING);
                event.setAttempts(0);
                event.setNextAttemptAt(now);
                event.setLastError(null);
            }
            outboxEventRepository.saveAll(failedEvents);
            return failedEvents.size();
        });

        int requeued = requeuedCount != null ? requeuedCount : 0;
        int relayed = outboxRelayService.relayPendingEvents();
        return ResponseEntity.ok(new OutboxRetryResponse(requeued, relayed));
    }

    private boolean isAuthorized(String providedKey) {
        if (adminApiKey == null || adminApiKey.isBlank() || providedKey == null || providedKey.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(
                adminApiKey.getBytes(StandardCharsets.UTF_8),
                providedKey.getBytes(StandardCharsets.UTF_8)
        );
    }

    private static void validatePagination(int page, int size) {
        if (page < 0) {
            throw new IllegalArgumentException("page must be greater than or equal to 0");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("size must be between 1 and " + MAX_PAGE_SIZE);
        }
    }
}

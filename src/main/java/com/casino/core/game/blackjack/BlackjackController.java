package com.casino.core.game.blackjack;

import com.casino.core.controller.SessionAccountHelper;
import com.casino.core.exception.InsufficientFundsException;
import com.casino.core.game.blackjack.dto.BlackjackActionRequest;
import com.casino.core.game.blackjack.dto.BlackjackRoundView;
import com.casino.core.game.blackjack.dto.StartBlackjackRequest;
import com.casino.core.game.blackjack.dto.StompBlackjackActionMessage;
import com.casino.core.ws.GameEventPublisher;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.handler.annotation.support.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.SessionAttribute;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.Principal;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * REST and STOMP endpoints for authoritative single-player Blackjack gameplay,
 * reconnect recovery, and paginated round history.
 */
@RestController
@RequestMapping("/api/games/blackjack")
public class BlackjackController {

    private static final Logger logger = LoggerFactory.getLogger(BlackjackController.class);
    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 128;
    private static final int MAX_BET_INTEGER_DIGITS = 15;
    private static final int MAX_BET_FRACTION_DIGITS = 4;
    private static final int MAX_PAGE_SIZE = 100;
    private static final Duration LOCK_TTL = Duration.ofMinutes(1);
    private static final Duration IDEMPOTENCY_TTL = Duration.ofHours(24);
    private static final String BLACKJACK_USER_QUEUE = "/queue/blackjack";
    private static final String ERROR_USER_QUEUE = "/queue/errors";

    private final BlackjackGameEngine blackjackGameEngine;
    private final GameEventPublisher gameEventPublisher;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public BlackjackController(BlackjackGameEngine blackjackGameEngine,
                               GameEventPublisher gameEventPublisher,
                               StringRedisTemplate redisTemplate,
                               ObjectMapper objectMapper) {
        this.blackjackGameEngine = blackjackGameEngine;
        this.gameEventPublisher = gameEventPublisher;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    @PostMapping("/rounds")
    public ResponseEntity<BlackjackRoundView> startRound(
            @Valid @RequestBody StartBlackjackRequest request,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @SessionAttribute(name = "account_id", required = false) String accountIdStr) {

        UUID accountId = SessionAccountHelper.parseAccountId(accountIdStr);
        if (accountId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        String normalizedKey = normalizeAndValidateRequiredIdempotencyKey(idempotencyKey);
        String idempKey = "idempotency:blackjack:start:" + accountId + ":" + normalizedKey;
        String lockKey = "lock:blackjack:start:" + accountId + ":" + normalizedKey;

        return executeIdempotentAndPublish(
                accountId,
                idempKey,
                lockKey,
                () -> blackjackGameEngine.startRound(accountId, request, normalizedKey)
        );
    }

    @PostMapping("/rounds/{roundId}/actions")
    public ResponseEntity<BlackjackRoundView> performAction(
            @PathVariable UUID roundId,
            @Valid @RequestBody BlackjackActionRequest request,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @SessionAttribute(name = "account_id", required = false) String accountIdStr) {

        UUID accountId = SessionAccountHelper.parseAccountId(accountIdStr);
        if (accountId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        String normalizedKey = normalizeAndValidateRequiredIdempotencyKey(idempotencyKey);
        String idempKey = "idempotency:blackjack:action:" + accountId + ":" + roundId + ":" + normalizedKey;
        String lockKey = "lock:blackjack:action:" + accountId + ":" + roundId + ":" + normalizedKey;

        return executeIdempotentAndPublish(
                accountId,
                idempKey,
                lockKey,
                () -> blackjackGameEngine.performAction(accountId, roundId, request, normalizedKey)
        );
    }

    @GetMapping("/rounds/active")
    public ResponseEntity<BlackjackRoundView> getActiveRound(
            @SessionAttribute(name = "account_id", required = false) String accountIdStr) {

        UUID accountId = SessionAccountHelper.parseAccountId(accountIdStr);
        if (accountId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        return blackjackGameEngine.getActiveRound(accountId)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @GetMapping("/rounds/{roundId}")
    public ResponseEntity<BlackjackRoundView> getRound(
            @PathVariable UUID roundId,
            @SessionAttribute(name = "account_id", required = false) String accountIdStr) {

        UUID accountId = SessionAccountHelper.parseAccountId(accountIdStr);
        if (accountId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        return ResponseEntity.ok(blackjackGameEngine.getRound(accountId, roundId));
    }

    @GetMapping("/history")
    public ResponseEntity<Page<BlackjackRoundView>> getHistory(
            @SessionAttribute(name = "account_id", required = false) String accountIdStr,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {

        UUID accountId = SessionAccountHelper.parseAccountId(accountIdStr);
        if (accountId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        if (page < 0) {
            throw new IllegalArgumentException("page must be greater than or equal to 0");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("size must be between 1 and " + MAX_PAGE_SIZE);
        }

        return ResponseEntity.ok(blackjackGameEngine.getHistory(accountId, PageRequest.of(page, size)));
    }

    @MessageMapping("/games/blackjack/start")
    public void handleStompStart(
            @Valid @Payload StartBlackjackRequest request,
            @Header(name = "Idempotency-Key", required = false) String idempotencyKey,
            Principal principal) {

        UUID accountId = requireStompAccountId(principal);
        validateStartRequest(request);
        String normalizedKey = normalizeOptionalIdempotencyKey(idempotencyKey);
        BlackjackRoundView view = blackjackGameEngine.startRound(accountId, request, normalizedKey);
        gameEventPublisher.sendToUser(accountId, BLACKJACK_USER_QUEUE, view);
    }

    @MessageMapping("/games/blackjack/action")
    public void handleStompAction(
            @Valid @Payload StompBlackjackActionMessage message,
            @Header(name = "Idempotency-Key", required = false) String idempotencyKey,
            Principal principal) {

        UUID accountId = requireStompAccountId(principal);
        validateActionMessage(message);
        String normalizedKey = normalizeOptionalIdempotencyKey(idempotencyKey);
        BlackjackRoundView view = blackjackGameEngine.performAction(
                accountId,
                message.roundId(),
                new BlackjackActionRequest(message.action()),
                normalizedKey
        );
        gameEventPublisher.sendToUser(accountId, BLACKJACK_USER_QUEUE, view);
    }

    @MessageExceptionHandler(Exception.class)
    public void handleStompException(Exception ex, Principal principal) {
        UUID accountId = SessionAccountHelper.parseAccountId(principal != null ? principal.getName() : null);
        if (accountId == null) {
            return;
        }
        logger.warn("STOMP Blackjack error for accountId={}: {}", accountId, ex.getMessage());
        gameEventPublisher.sendToUser(accountId, ERROR_USER_QUEUE, Map.of("error", sanitizeStompErrorMessage(ex)));
    }

    private ResponseEntity<BlackjackRoundView> executeIdempotentAndPublish(
            UUID accountId,
            String idempKey,
            String lockKey,
            Supplier<BlackjackRoundView> engineCall) {

        boolean lockAcquired = false;
        try {
            String cachedJson = redisTemplate.opsForValue().get(idempKey);
            if (cachedJson != null) {
                try {
                    BlackjackRoundView cachedView = objectMapper.readValue(cachedJson, BlackjackRoundView.class);
                    return ResponseEntity.ok(cachedView);
                } catch (Exception e) {
                    logger.warn("Failed to deserialize cached Blackjack response for key: {}", idempKey, e);
                }
            }

            Boolean isNew = redisTemplate.opsForValue().setIfAbsent(lockKey, "PENDING", LOCK_TTL);
            if (Boolean.FALSE.equals(isNew)) {
                return ResponseEntity.status(HttpStatus.CONFLICT).build();
            }
            lockAcquired = Boolean.TRUE.equals(isNew);
        } catch (Exception e) {
            logger.warn("Redis idempotency check failed for key: {}, continuing in degraded mode", idempKey, e);
        }

        BlackjackRoundView view;
        try {
            view = engineCall.get();
        } catch (RuntimeException | Error ex) {
            releaseLockQuietly(lockAcquired, lockKey);
            throw ex;
        }

        try {
            String serialized = objectMapper.writeValueAsString(view);
            redisTemplate.opsForValue().set(idempKey, serialized, IDEMPOTENCY_TTL);
        } catch (Exception e) {
            logger.warn("Failed to cache Blackjack response for key: {}", idempKey, e);
        }

        releaseLockQuietly(lockAcquired, lockKey);
        publishBlackjackViewQuietly(accountId, view);

        return ResponseEntity.ok(view);
    }

    private void publishBlackjackViewQuietly(UUID accountId, BlackjackRoundView view) {
        try {
            gameEventPublisher.sendToUser(accountId, BLACKJACK_USER_QUEUE, view);
        } catch (Exception e) {
            logger.warn("Failed to publish Blackjack update over WebSocket for accountId={}", accountId, e);
        }
    }

    private void releaseLockQuietly(boolean lockAcquired, String lockKey) {
        if (!lockAcquired) {
            return;
        }
        try {
            redisTemplate.delete(lockKey);
        } catch (Exception e) {
            logger.warn("Failed to release Redis lock key: {}", lockKey, e);
        }
    }

    private static UUID requireStompAccountId(Principal principal) {
        UUID accountId = SessionAccountHelper.parseAccountId(principal != null ? principal.getName() : null);
        if (accountId == null) {
            throw new IllegalStateException("Unauthenticated WebSocket session");
        }
        return accountId;
    }

    private static void validateStartRequest(StartBlackjackRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("request must not be null");
        }
        BigDecimal betAmount = request.betAmount();
        if (betAmount == null || betAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("betAmount must be greater than 0");
        }
        BigDecimal normalized;
        try {
            normalized = betAmount.setScale(MAX_BET_FRACTION_DIGITS, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException(
                    "betAmount must have at most " + MAX_BET_INTEGER_DIGITS
                            + " integer digits and " + MAX_BET_FRACTION_DIGITS + " decimal places",
                    ex
            );
        }
        if (normalized.precision() - normalized.scale() > MAX_BET_INTEGER_DIGITS) {
            throw new IllegalArgumentException(
                    "betAmount must have at most " + MAX_BET_INTEGER_DIGITS
                            + " integer digits and " + MAX_BET_FRACTION_DIGITS + " decimal places"
            );
        }
    }

    private static void validateActionMessage(StompBlackjackActionMessage message) {
        if (message == null) {
            throw new IllegalArgumentException("message must not be null");
        }
        if (message.roundId() == null) {
            throw new IllegalArgumentException("roundId must not be null");
        }
        if (message.action() == null) {
            throw new IllegalArgumentException("action must not be null");
        }
    }

    private static String normalizeAndValidateRequiredIdempotencyKey(String idempotencyKey) {
        String normalizedKey = idempotencyKey != null ? idempotencyKey.trim() : "";
        if (normalizedKey.isBlank() || normalizedKey.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new IllegalArgumentException(
                    "Idempotency-Key must be non-blank and at most " + MAX_IDEMPOTENCY_KEY_LENGTH + " characters"
            );
        }
        return normalizedKey;
    }

    private static String normalizeOptionalIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null) {
            return null;
        }
        return normalizeAndValidateRequiredIdempotencyKey(idempotencyKey);
    }

    private static String sanitizeStompErrorMessage(Exception ex) {
        if (ex instanceof DataIntegrityViolationException) {
            return "Request violates data integrity or duplicate constraint";
        }
        if (ex instanceof IllegalArgumentException
                || ex instanceof IllegalStateException
                || ex instanceof InsufficientFundsException) {
            String message = ex.getMessage();
            return (message != null && !message.isBlank()) ? message : "Request rejected";
        }
        if (ex instanceof MessageConversionException
                || ex instanceof MethodArgumentNotValidException) {
            return "Invalid Blackjack request payload";
        }
        return "Unexpected error processing Blackjack request";
    }
}

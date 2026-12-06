package com.casino.core.game.dice;

import com.casino.core.controller.SessionAccountHelper;
import com.casino.core.game.dice.dto.DiceBetHistoryItem;
import com.casino.core.game.dice.dto.DiceBetRequest;
import com.casino.core.game.dice.dto.DiceBetResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.SessionAttribute;

import java.time.Duration;
import java.util.UUID;

/**
 * REST endpoints for idempotent Dice gameplay and paginated round history.
 */
@RestController
@RequestMapping("/api/games/dice")
public class DiceController {

    private static final Logger logger = LoggerFactory.getLogger(DiceController.class);
    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 128;
    private static final int MAX_PAGE_SIZE = 100;
    private static final Duration LOCK_TTL = Duration.ofMinutes(1);
    private static final Duration IDEMPOTENCY_TTL = Duration.ofHours(24);

    private final DiceGameEngine diceGameEngine;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public DiceController(DiceGameEngine diceGameEngine,
                          StringRedisTemplate redisTemplate,
                          ObjectMapper objectMapper) {
        this.diceGameEngine = diceGameEngine;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    @PostMapping("/bet")
    public ResponseEntity<DiceBetResponse> playBet(
            @Valid @RequestBody DiceBetRequest request,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @SessionAttribute(name = "account_id", required = false) String accountIdStr) {

        UUID accountId = SessionAccountHelper.parseAccountId(accountIdStr);
        if (accountId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        String normalizedKey = idempotencyKey.trim();
        if (normalizedKey.isBlank() || normalizedKey.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new IllegalArgumentException(
                    "Idempotency-Key must be non-blank and at most " + MAX_IDEMPOTENCY_KEY_LENGTH + " characters"
            );
        }

        String idempKey = "idempotency:dice:" + accountId + ":" + normalizedKey;
        String lockKey = "lock:dice:" + accountId + ":" + normalizedKey;

        boolean lockAcquired = false;
        try {
            String cachedJson = redisTemplate.opsForValue().get(idempKey);
            if (cachedJson != null) {
                try {
                    DiceBetResponse cachedResponse = objectMapper.readValue(cachedJson, DiceBetResponse.class);
                    return ResponseEntity.ok(cachedResponse);
                } catch (Exception e) {
                    logger.warn("Failed to deserialize cached Dice response for key: {}", idempKey, e);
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

        DiceBetResponse response;
        try {
            response = diceGameEngine.play(accountId, request, normalizedKey);
        } catch (RuntimeException | Error ex) {
            releaseLockQuietly(lockAcquired, lockKey);
            throw ex;
        }

        try {
            String serialized = objectMapper.writeValueAsString(response);
            redisTemplate.opsForValue().set(idempKey, serialized, IDEMPOTENCY_TTL);
        } catch (Exception e) {
            logger.warn("Failed to cache Dice response for key: {}", idempKey, e);
        }

        releaseLockQuietly(lockAcquired, lockKey);

        return ResponseEntity.ok(response);
    }

    @GetMapping("/history")
    public ResponseEntity<Page<DiceBetHistoryItem>> getHistory(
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
        return ResponseEntity.ok(diceGameEngine.getHistory(accountId, PageRequest.of(page, size)));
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
}

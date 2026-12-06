package com.casino.core.controller;

import com.casino.core.dto.TransactionRequest;
import com.casino.core.service.WalletService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.SessionAttribute;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@RestController
@RequestMapping("/api/wallet")
public class WalletController {

    private static final Logger logger = LoggerFactory.getLogger(WalletController.class);
    private final WalletService walletService;
    private final StringRedisTemplate redisTemplate;

    public WalletController(WalletService walletService, StringRedisTemplate redisTemplate) {
        this.walletService = walletService;
        this.redisTemplate = redisTemplate;
    }

    @GetMapping("/balance")
    public ResponseEntity<BigDecimal> getBalance(
            @SessionAttribute(name = "account_id", required = false) String accountIdStr) {
        UUID accountId = SessionAccountHelper.parseAccountId(accountIdStr);
        if (accountId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(walletService.getBalance(accountId));
    }

    @PostMapping("/transactions")
    public ResponseEntity<BigDecimal> processTransaction(
            @jakarta.validation.Valid @RequestBody TransactionRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String headerIdempotencyKey,
            @SessionAttribute(name = "account_id", required = false) String accountIdStr) {

        UUID accountId = SessionAccountHelper.parseAccountId(accountIdStr);
        if (accountId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        String idempotencyKey = headerIdempotencyKey != null ? headerIdempotencyKey : request.getIdempotencyKey();
        if (idempotencyKey != null && idempotencyKey.isBlank()) {
            idempotencyKey = null;
        }
        String idempotencyRedisKey = null;
        String lockRedisKey = null;

        if (idempotencyKey != null) {
            idempotencyRedisKey = "idempotency:wallet:" + accountId + ":" + idempotencyKey;
            lockRedisKey = "lock:wallet:" + accountId + ":" + idempotencyKey;
            try {
                String cached = redisTemplate.opsForValue().get(idempotencyRedisKey);
                if (cached != null) {
                    try {
                        return ResponseEntity.ok(new BigDecimal(cached));
                    } catch (NumberFormatException e) {
                        logger.warn("Invalid cached value for idempotency key: {}", idempotencyRedisKey, e);
                    }
                }

                Boolean isNew = redisTemplate.opsForValue().setIfAbsent(lockRedisKey, "PENDING", Duration.ofMinutes(1));
                if (Boolean.FALSE.equals(isNew)) {
                    return ResponseEntity.status(HttpStatus.CONFLICT).build();
                }
            } catch (Exception e) {
                logger.warn("Redis operations failed for idempotency key: {}", idempotencyRedisKey, e);
            }
        }

        BigDecimal newBalance = walletService.processTransaction(
                accountId,
                request.getAmount(),
                request.getType(),
                idempotencyKey
        );

        if (idempotencyRedisKey != null) {
            try {
                redisTemplate.opsForValue().set(idempotencyRedisKey, newBalance.toString(), 24, TimeUnit.HOURS);
            } catch (Exception e) {
                logger.warn("Redis set failed for idempotency key: {}", idempotencyRedisKey, e);
            }
        }

        return ResponseEntity.ok(newBalance);
    }
}

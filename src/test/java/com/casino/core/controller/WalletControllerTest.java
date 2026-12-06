package com.casino.core.controller;

import com.casino.core.exception.GlobalExceptionHandler;
import com.casino.core.service.WalletService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

public class WalletControllerTest {

    private MockMvc mockMvc;
    private StubWalletService walletService;
    private InMemoryStringRedisTemplate redisTemplate;

    @BeforeEach
    public void setUp() {
        walletService = new StubWalletService();
        redisTemplate = new InMemoryStringRedisTemplate();
        WalletController controller = new WalletController(walletService, redisTemplate);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    public void testGetBalanceUnauthorizedWithoutSession() throws Exception {
        mockMvc.perform(get("/api/wallet/balance"))
                .andExpect(status().isUnauthorized());

        assertEquals(0, redisTemplate.redisOpsCount.get());
    }

    @Test
    public void testInvalidOrBlankSessionAccountIdReturns401WithoutTouchingRedis() throws Exception {
        String requestBody = "{\"amount\": 50.0, \"type\": \"DEPOSIT\", \"idempotencyKey\": \"test-key\"}";

        mockMvc.perform(get("/api/wallet/balance")
                        .sessionAttr("account_id", "   "))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/wallet/balance")
                        .sessionAttr("account_id", "not-a-uuid"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/wallet/transactions")
                        .sessionAttr("account_id", "   ")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/wallet/transactions")
                        .sessionAttr("account_id", "invalid-uuid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isUnauthorized());

        assertEquals(0, redisTemplate.redisOpsCount.get());
        assertEquals(0, walletService.processTransactionCalls.get());
    }

    @Test
    public void testGetBalanceReturnsAccountBalance() throws Exception {
        UUID accountId = UUID.randomUUID();
        walletService.nextBalance = new BigDecimal("10000.0000");

        mockMvc.perform(get("/api/wallet/balance")
                        .sessionAttr("account_id", accountId.toString()))
                .andExpect(status().isOk())
                .andExpect(content().string("10000.0000"));

        assertEquals(accountId, walletService.lastBalanceAccountId);
    }

    @Test
    public void testProcessTransactionUnauthorizedWithoutSession() throws Exception {
        String requestBody = "{\"amount\": 50.0, \"type\": \"DEPOSIT\", \"idempotencyKey\": \"test-key\"}";

        mockMvc.perform(post("/api/wallet/transactions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isUnauthorized());
    }

    @Test
    public void testProcessTransactionValidRequestScopesRedisKeys() throws Exception {
        UUID accountId = UUID.randomUUID();
        walletService.nextTransactionBalance = new BigDecimal("100.00");

        String requestBody = "{\"amount\": 50.0, \"type\": \"DEPOSIT\", \"idempotencyKey\": \"test-key\"}";

        mockMvc.perform(post("/api/wallet/transactions")
                        .sessionAttr("account_id", accountId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isOk())
                .andExpect(content().string("100.00"));

        assertEquals(1, walletService.processTransactionCalls.get());
        assertEquals("100.00", redisTemplate.store.get("idempotency:wallet:" + accountId + ":test-key"));
        assertEquals("PENDING", redisTemplate.store.get("lock:wallet:" + accountId + ":test-key"));
    }

    @Test
    public void testProcessTransactionInvalidRequest() throws Exception {
        String requestBody = "{\"amount\": -50.0, \"type\": \"DEPOSIT\"}";

        mockMvc.perform(post("/api/wallet/transactions")
                        .sessionAttr("account_id", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isBadRequest());

        assertEquals(0, walletService.processTransactionCalls.get());
    }

    @Test
    public void testProcessTransactionIdempotencyReplayReturnsCachedBalance() throws Exception {
        UUID accountId = UUID.randomUUID();
        redisTemplate.store.put("idempotency:wallet:" + accountId + ":replay-key", "250.5000");

        String requestBody = "{\"amount\": 50.0, \"type\": \"DEPOSIT\", \"idempotencyKey\": \"replay-key\"}";

        mockMvc.perform(post("/api/wallet/transactions")
                        .sessionAttr("account_id", accountId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isOk())
                .andExpect(content().string("250.5000"));

        assertEquals(0, walletService.processTransactionCalls.get());
    }

    @Test
    public void testProcessTransactionConcurrentLockReturnsConflict() throws Exception {
        UUID accountId = UUID.randomUUID();
        redisTemplate.store.put("lock:wallet:" + accountId + ":dup-key", "PENDING");

        String requestBody = "{\"amount\": 50.0, \"type\": \"DEPOSIT\"}";

        mockMvc.perform(post("/api/wallet/transactions")
                        .sessionAttr("account_id", accountId.toString())
                        .header("Idempotency-Key", "dup-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isConflict());

        assertEquals(0, walletService.processTransactionCalls.get());
    }

    @Test
    public void testProcessTransactionIdempotencyKeysIsolatedAcrossAccounts() throws Exception {
        UUID accountA = UUID.randomUUID();
        UUID accountB = UUID.randomUUID();
        walletService.nextTransactionBalance = new BigDecimal("500.00");

        String requestBody = "{\"amount\": 50.0, \"type\": \"DEPOSIT\", \"idempotencyKey\": \"shared-key\"}";

        mockMvc.perform(post("/api/wallet/transactions")
                        .sessionAttr("account_id", accountA.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/wallet/transactions")
                        .sessionAttr("account_id", accountB.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isOk());

        assertEquals(2, walletService.processTransactionCalls.get());
        assertTrue(redisTemplate.store.containsKey("idempotency:wallet:" + accountA + ":shared-key"));
        assertTrue(redisTemplate.store.containsKey("idempotency:wallet:" + accountB + ":shared-key"));
    }

    @Test
    public void testProcessTransactionNormalizesBlankIdempotencyKeyToNull() throws Exception {
        UUID accountId = UUID.randomUUID();
        walletService.nextTransactionBalance = new BigDecimal("150.00");

        String requestBody = "{\"amount\": 50.0, \"type\": \"DEPOSIT\", \"idempotencyKey\": \"   \"}";

        mockMvc.perform(post("/api/wallet/transactions")
                        .sessionAttr("account_id", accountId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isOk())
                .andExpect(content().string("150.00"));

        assertEquals(1, walletService.processTransactionCalls.get());
        assertEquals(null, walletService.lastIdempotencyKey);
        assertEquals(0, redisTemplate.redisOpsCount.get());
    }

    private static class StubWalletService extends WalletService {
        private BigDecimal nextBalance = BigDecimal.ZERO;
        private BigDecimal nextTransactionBalance = BigDecimal.ZERO;
        private UUID lastBalanceAccountId;
        private String lastIdempotencyKey;
        private final AtomicInteger processTransactionCalls = new AtomicInteger(0);

        StubWalletService() {
            super(null, null);
        }

        @Override
        public BigDecimal getBalance(UUID accountId) {
            this.lastBalanceAccountId = accountId;
            return nextBalance;
        }

        @Override
        public BigDecimal processTransaction(UUID accountId, BigDecimal amount, String type, String idempotencyKey) {
            processTransactionCalls.incrementAndGet();
            this.lastIdempotencyKey = idempotencyKey;
            return nextTransactionBalance;
        }
    }

    private static class InMemoryStringRedisTemplate extends StringRedisTemplate {
        private final Map<String, String> store = new ConcurrentHashMap<>();
        private final AtomicInteger redisOpsCount = new AtomicInteger(0);
        @SuppressWarnings("unchecked")
        private final ValueOperations<String, String> valueOps = (ValueOperations<String, String>) Proxy.newProxyInstance(
                ValueOperations.class.getClassLoader(),
                new Class<?>[]{ValueOperations.class},
                (proxy, method, args) -> {
                    redisOpsCount.incrementAndGet();
                    return switch (method.getName()) {
                        case "get" -> store.get(String.valueOf(args[0]));
                        case "set" -> {
                            store.put(String.valueOf(args[0]), String.valueOf(args[1]));
                            yield null;
                        }
                        case "setIfAbsent" -> store.putIfAbsent(String.valueOf(args[0]), String.valueOf(args[1])) == null;
                        default -> throw new UnsupportedOperationException("Unexpected ValueOperations call: " + method.getName());
                    };
                }
        );

        @Override
        public ValueOperations<String, String> opsForValue() {
            return valueOps;
        }
    }
}

package com.casino.core.event.worker;

import com.casino.core.exception.GlobalExceptionHandler;
import com.casino.core.game.GameType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class StatsControllerTest {

    private MockMvc mockMvc;
    private Map<UUID, List<PlayerStats>> statsByAccount;

    @BeforeEach
    void setUp() {
        statsByAccount = new ConcurrentHashMap<>();

        PlayerStatsRepository playerStatsRepository = (PlayerStatsRepository) Proxy.newProxyInstance(
                PlayerStatsRepository.class.getClassLoader(),
                new Class<?>[]{PlayerStatsRepository.class},
                (proxy, method, args) -> {
                    if ("findByAccountIdOrderByGameTypeAsc".equals(method.getName())) {
                        return statsByAccount.getOrDefault((UUID) args[0], List.of());
                    }
                    throw new UnsupportedOperationException("Unexpected call: " + method.getName());
                }
        );

        IdempotentEventExecutor executor = new IdempotentEventExecutor(
                (ProcessedEventRepository) Proxy.newProxyInstance(
                        ProcessedEventRepository.class.getClassLoader(),
                        new Class<?>[]{ProcessedEventRepository.class},
                        (proxy, method, args) -> null
                ),
                new NoOpTransactionManager()
        );

        StatsWorkerService statsWorkerService = new StatsWorkerService(executor, playerStatsRepository);
        StatsController controller = new StatsController(statsWorkerService);

        ObjectMapper objectMapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper))
                .build();
    }

    @Test
    void getMyStatsReturns401WhenUnauthenticatedOrInvalidSession() throws Exception {
        mockMvc.perform(get("/api/stats/me"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/stats/me")
                        .sessionAttr("account_id", "   "))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/stats/me")
                        .sessionAttr("account_id", "not-a-uuid"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void getMyStatsReturnsEmptySummaryWhenAccountHasNoStats() throws Exception {
        UUID accountId = UUID.randomUUID();

        mockMvc.perform(get("/api/stats/me")
                        .sessionAttr("account_id", accountId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountId").value(accountId.toString()))
                .andExpect(jsonPath("$.totalBets").value(0))
                .andExpect(jsonPath("$.totalWins").value(0))
                .andExpect(jsonPath("$.totalWagered").value(0.0))
                .andExpect(jsonPath("$.totalPayout").value(0.0))
                .andExpect(jsonPath("$.netProfit").value(0.0))
                .andExpect(jsonPath("$.biggestPayout").value(0.0))
                .andExpect(jsonPath("$.byGame").isArray())
                .andExpect(jsonPath("$.byGame").isEmpty());
    }

    @Test
    void getMyStatsReturnsAggregatedMultiGameTotals() throws Exception {
        UUID accountId = UUID.randomUUID();
        Instant dicePlayedAt = Instant.parse("2026-12-07T07:00:00Z");
        Instant bjPlayedAt = Instant.parse("2026-12-07T07:10:00Z");

        PlayerStats diceStats = new PlayerStats();
        diceStats.setId(UUID.randomUUID());
        diceStats.setAccountId(accountId);
        diceStats.setGameType(GameType.DICE);
        diceStats.setTotalBets(3L);
        diceStats.setTotalWins(2L);
        diceStats.setTotalWagered(new BigDecimal("150.0000"));
        diceStats.setTotalPayout(new BigDecimal("210.0000"));
        diceStats.setNetProfit(new BigDecimal("60.0000"));
        diceStats.setBiggestPayout(new BigDecimal("120.0000"));
        diceStats.setLastPlayedAt(dicePlayedAt);

        PlayerStats bjStats = new PlayerStats();
        bjStats.setId(UUID.randomUUID());
        bjStats.setAccountId(accountId);
        bjStats.setGameType(GameType.BLACKJACK);
        bjStats.setTotalBets(2L);
        bjStats.setTotalWins(1L);
        bjStats.setTotalWagered(new BigDecimal("200.0000"));
        bjStats.setTotalPayout(new BigDecimal("250.0000"));
        bjStats.setNetProfit(new BigDecimal("50.0000"));
        bjStats.setBiggestPayout(new BigDecimal("250.0000"));
        bjStats.setLastPlayedAt(bjPlayedAt);

        statsByAccount.put(accountId, List.of(bjStats, diceStats));

        mockMvc.perform(get("/api/stats/me")
                        .sessionAttr("account_id", accountId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountId").value(accountId.toString()))
                .andExpect(jsonPath("$.totalBets").value(5))
                .andExpect(jsonPath("$.totalWins").value(3))
                .andExpect(jsonPath("$.totalWagered").value(350.0))
                .andExpect(jsonPath("$.totalPayout").value(460.0))
                .andExpect(jsonPath("$.netProfit").value(110.0))
                .andExpect(jsonPath("$.biggestPayout").value(250.0))
                .andExpect(jsonPath("$.byGame.length()").value(2))
                .andExpect(jsonPath("$.byGame[0].gameType").value("BLACKJACK"))
                .andExpect(jsonPath("$.byGame[1].gameType").value("DICE"));
    }

    private static final class NoOpTransactionManager extends org.springframework.transaction.support.AbstractPlatformTransactionManager {
        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, org.springframework.transaction.TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(org.springframework.transaction.support.DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(org.springframework.transaction.support.DefaultTransactionStatus status) {
        }
    }
}

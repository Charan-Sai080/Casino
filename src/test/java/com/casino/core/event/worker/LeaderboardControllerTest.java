package com.casino.core.event.worker;

import com.casino.core.exception.GlobalExceptionHandler;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.DefaultTypedTuple;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class LeaderboardControllerTest {

    private MockMvc mockMvc;
    private Map<String, Set<ZSetOperations.TypedTuple<String>>> zsets;

    @BeforeEach
    void setUp() {
        zsets = new LinkedHashMap<>();

        @SuppressWarnings("unchecked")
        ZSetOperations<String, String> zSetOps = (ZSetOperations<String, String>) Proxy.newProxyInstance(
                ZSetOperations.class.getClassLoader(),
                new Class<?>[]{ZSetOperations.class},
                (proxy, method, args) -> {
                    if ("reverseRangeWithScores".equals(method.getName())) {
                        String key = (String) args[0];
                        long start = (Long) args[1];
                        long end = (Long) args[2];
                        Set<ZSetOperations.TypedTuple<String>> tuples = zsets.getOrDefault(key, Set.of());
                        return tuples.stream()
                                .skip(start)
                                .limit((end - start) + 1)
                                .collect(LinkedHashSet::new, Set::add, Set::addAll);
                    }
                    throw new UnsupportedOperationException("Unexpected call: " + method.getName());
                }
        );

        StringRedisTemplate redisTemplate = new StringRedisTemplate() {
            @Override
            public ZSetOperations<String, String> opsForZSet() {
                return zSetOps;
            }
        };

        PlayerStatsRepository playerStatsRepository = (PlayerStatsRepository) Proxy.newProxyInstance(
                PlayerStatsRepository.class.getClassLoader(),
                new Class<?>[]{PlayerStatsRepository.class},
                (proxy, method, args) -> List.of()
        );

        LeaderboardQueryService queryService = new LeaderboardQueryService(redisTemplate, playerStatsRepository);
        LeaderboardController controller = new LeaderboardController(queryService);

        ObjectMapper objectMapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper))
                .build();
    }

    @Test
    void getLeaderboardReturnsNetProfitAndWageredEntries() throws Exception {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        Set<ZSetOperations.TypedTuple<String>> netProfitSet = new LinkedHashSet<>();
        netProfitSet.add(new DefaultTypedTuple<>(first.toString(), 500.25));
        netProfitSet.add(new DefaultTypedTuple<>(second.toString(), 120.0));
        zsets.put(LeaderboardMetric.NET_PROFIT.redisKey(), netProfitSet);

        Set<ZSetOperations.TypedTuple<String>> wageredSet = new LinkedHashSet<>();
        wageredSet.add(new DefaultTypedTuple<>(second.toString(), 2500.0));
        wageredSet.add(new DefaultTypedTuple<>(first.toString(), 1000.0));
        zsets.put(LeaderboardMetric.WAGERED.redisKey(), wageredSet);

        mockMvc.perform(get("/api/leaderboard"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].rank").value(1))
                .andExpect(jsonPath("$[0].accountId").value(first.toString()))
                .andExpect(jsonPath("$[0].score").value(500.25))
                .andExpect(jsonPath("$[1].rank").value(2))
                .andExpect(jsonPath("$[1].accountId").value(second.toString()));

        mockMvc.perform(get("/api/leaderboard")
                        .param("metric", "WAGERED")
                        .param("limit", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].rank").value(1))
                .andExpect(jsonPath("$[0].accountId").value(second.toString()))
                .andExpect(jsonPath("$[0].score").value(2500.0));
    }

    @Test
    void getLeaderboardReturns400OnInvalidMetricOrLimit() throws Exception {
        mockMvc.perform(get("/api/leaderboard")
                        .param("metric", "INVALID_METRIC"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/leaderboard")
                        .param("limit", "0"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/leaderboard")
                        .param("limit", "-5"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/leaderboard")
                        .param("limit", "101"))
                .andExpect(status().isBadRequest());
    }
}

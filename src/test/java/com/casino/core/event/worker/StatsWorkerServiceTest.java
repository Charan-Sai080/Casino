package com.casino.core.event.worker;

import com.casino.core.event.GameResolvedEvent;
import com.casino.core.event.GameResolvedPayload;
import com.casino.core.game.GameType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StatsWorkerServiceTest {

    private Set<String> processedKeys;
    private Map<String, PlayerStats> statsStore;
    private StatsWorkerService statsWorkerService;

    @BeforeEach
    void setUp() {
        processedKeys = new HashSet<>();
        statsStore = new HashMap<>();

        ProcessedEventRepository processedEventRepository = (ProcessedEventRepository) Proxy.newProxyInstance(
                ProcessedEventRepository.class.getClassLoader(),
                new Class<?>[]{ProcessedEventRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "existsByConsumerGroupAndEventId" ->
                            processedKeys.contains(args[0] + ":" + args[1]);
                    case "saveAndFlush" -> {
                        ProcessedEvent event = (ProcessedEvent) args[0];
                        processedKeys.add(event.getConsumerGroup() + ":" + event.getEventId());
                        yield event;
                    }
                    default -> throw new UnsupportedOperationException("Unexpected call: " + method.getName());
                }
        );

        PlayerStatsRepository playerStatsRepository = (PlayerStatsRepository) Proxy.newProxyInstance(
                PlayerStatsRepository.class.getClassLoader(),
                new Class<?>[]{PlayerStatsRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "findByAccountIdAndGameTypeForUpdate" -> {
                        UUID accountId = (UUID) args[0];
                        GameType gameType = (GameType) args[1];
                        yield Optional.ofNullable(statsStore.get(key(accountId, gameType)));
                    }
                    case "saveAndFlush" -> {
                        PlayerStats stats = (PlayerStats) args[0];
                        statsStore.put(key(stats.getAccountId(), stats.getGameType()), stats);
                        yield stats;
                    }
                    case "findByAccountIdOrderByGameTypeAsc" -> {
                        UUID accountId = (UUID) args[0];
                        yield statsStore.values().stream()
                                .filter(s -> accountId.equals(s.getAccountId()))
                                .sorted(Comparator.comparing(s -> s.getGameType().name()))
                                .toList();
                    }
                    default -> throw new UnsupportedOperationException("Unexpected call: " + method.getName());
                }
        );

        AbstractPlatformTransactionManager txManager = new AbstractPlatformTransactionManager() {
            @Override
            protected Object doGetTransaction() {
                return new Object();
            }

            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
            }

            @Override
            protected void doCommit(DefaultTransactionStatus status) {
            }

            @Override
            protected void doRollback(DefaultTransactionStatus status) {
            }
        };

        IdempotentEventExecutor executor = new IdempotentEventExecutor(processedEventRepository, txManager);
        statsWorkerService = new StatsWorkerService(executor, playerStatsRepository);
    }

    @Test
    void aggregatesWinLossBiggestPayoutAndMultiGameStatsPerAccount() {
        UUID accountId = UUID.randomUUID();
        Instant t1 = Instant.parse("2026-12-07T07:00:00Z");
        Instant t2 = Instant.parse("2026-12-07T07:05:00Z");
        Instant t3 = Instant.parse("2026-12-07T07:10:00Z");

        GameResolvedEvent diceWin = GameResolvedEvent.of(new GameResolvedPayload(
                UUID.randomUUID(),
                accountId,
                GameType.DICE,
                new BigDecimal("100.0000"),
                new BigDecimal("198.0000"),
                new BigDecimal("98.0000"),
                true,
                "WIN",
                t1
        ));

        GameResolvedEvent diceLoss = GameResolvedEvent.of(new GameResolvedPayload(
                UUID.randomUUID(),
                accountId,
                GameType.DICE,
                new BigDecimal("50.0000"),
                BigDecimal.ZERO,
                new BigDecimal("-50.0000"),
                false,
                "LOSS",
                t2
        ));

        GameResolvedEvent bjWin = GameResolvedEvent.of(new GameResolvedPayload(
                UUID.randomUUID(),
                accountId,
                GameType.BLACKJACK,
                new BigDecimal("200.0000"),
                new BigDecimal("500.0000"),
                new BigDecimal("300.0000"),
                true,
                "PLAYER_BLACKJACK",
                t3
        ));

        statsWorkerService.handleGameResolved(diceWin);
        statsWorkerService.handleGameResolved(diceLoss);
        statsWorkerService.handleGameResolved(bjWin);

        List<PlayerStats> result = statsWorkerService.getStatsForAccount(accountId);
        assertEquals(2, result.size());

        PlayerStats bjStats = result.get(0);
        assertEquals(GameType.BLACKJACK, bjStats.getGameType());
        assertEquals(1L, bjStats.getTotalBets());
        assertEquals(1L, bjStats.getTotalWins());
        assertEquals(new BigDecimal("200.0000"), bjStats.getTotalWagered());
        assertEquals(new BigDecimal("500.0000"), bjStats.getTotalPayout());
        assertEquals(new BigDecimal("300.0000"), bjStats.getNetProfit());
        assertEquals(new BigDecimal("500.0000"), bjStats.getBiggestPayout());
        assertEquals(t3, bjStats.getLastPlayedAt());

        PlayerStats diceStats = result.get(1);
        assertEquals(GameType.DICE, diceStats.getGameType());
        assertEquals(2L, diceStats.getTotalBets());
        assertEquals(1L, diceStats.getTotalWins());
        assertEquals(new BigDecimal("150.0000"), diceStats.getTotalWagered());
        assertEquals(new BigDecimal("198.0000"), diceStats.getTotalPayout());
        assertEquals(new BigDecimal("48.0000"), diceStats.getNetProfit());
        assertEquals(new BigDecimal("198.0000"), diceStats.getBiggestPayout());
        assertEquals(t2, diceStats.getLastPlayedAt());
    }

    @Test
    void skipsDuplicateEventIdempotently() {
        UUID accountId = UUID.randomUUID();
        GameResolvedEvent event = GameResolvedEvent.of(new GameResolvedPayload(
                UUID.randomUUID(),
                accountId,
                GameType.DICE,
                new BigDecimal("25.0000"),
                new BigDecimal("50.0000"),
                new BigDecimal("25.0000"),
                true,
                "WIN",
                Instant.parse("2026-12-07T07:15:00Z")
        ));

        statsWorkerService.handleGameResolved(event);
        statsWorkerService.handleGameResolved(event);

        List<PlayerStats> result = statsWorkerService.getStatsForAccount(accountId);
        assertEquals(1, result.size());
        assertEquals(1L, result.get(0).getTotalBets());
        assertEquals(1L, result.get(0).getTotalWins());
        assertEquals(new BigDecimal("25.0000"), result.get(0).getTotalWagered());
        assertEquals(new BigDecimal("50.0000"), result.get(0).getTotalPayout());
        assertEquals(new BigDecimal("25.0000"), result.get(0).getNetProfit());
    }

    private static String key(UUID accountId, GameType gameType) {
        return accountId + ":" + gameType.name();
    }
}

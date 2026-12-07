package com.casino.core.event.worker;

import com.casino.core.event.GameResolvedEvent;
import com.casino.core.event.GameResolvedPayload;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Idempotent consumer worker that maintains aggregated {@link PlayerStats} rows in PostgreSQL.
 */
@Service
public class StatsWorkerService {

    public static final String CONSUMER_GROUP = "stats-worker";

    private final IdempotentEventExecutor idempotentEventExecutor;
    private final PlayerStatsRepository playerStatsRepository;

    public StatsWorkerService(
            IdempotentEventExecutor idempotentEventExecutor,
            PlayerStatsRepository playerStatsRepository
    ) {
        this.idempotentEventExecutor = idempotentEventExecutor;
        this.playerStatsRepository = playerStatsRepository;
    }

    public void handleGameResolved(GameResolvedEvent event) {
        Objects.requireNonNull(event, "event must not be null");
        Objects.requireNonNull(event.eventId(), "event.eventId must not be null");
        Objects.requireNonNull(event.eventType(), "event.eventType must not be null");
        GameResolvedPayload payload = Objects.requireNonNull(event.payload(), "event.payload must not be null");
        Objects.requireNonNull(payload.accountId(), "payload.accountId must not be null");
        Objects.requireNonNull(payload.gameType(), "payload.gameType must not be null");
        Objects.requireNonNull(payload.betAmount(), "payload.betAmount must not be null");
        Objects.requireNonNull(payload.payout(), "payload.payout must not be null");
        Objects.requireNonNull(payload.netProfit(), "payload.netProfit must not be null");

        idempotentEventExecutor.executeIdempotently(
                CONSUMER_GROUP,
                event.eventId(),
                event.eventType(),
                () -> {
                    PlayerStats stats = playerStatsRepository
                            .findByAccountIdAndGameTypeForUpdate(payload.accountId(), payload.gameType())
                            .orElseGet(() -> newStats(payload));

                    stats.setTotalBets(stats.getTotalBets() + 1L);
                    if (payload.won()) {
                        stats.setTotalWins(stats.getTotalWins() + 1L);
                    }
                    stats.setTotalWagered(scaleMoney(stats.getTotalWagered().add(payload.betAmount())));
                    stats.setTotalPayout(scaleMoney(stats.getTotalPayout().add(payload.payout())));
                    stats.setNetProfit(scaleMoney(stats.getNetProfit().add(payload.netProfit())));

                    BigDecimal scaledPayout = scaleMoney(payload.payout());
                    if (scaledPayout.compareTo(stats.getBiggestPayout()) > 0) {
                        stats.setBiggestPayout(scaledPayout);
                    }

                    Instant playedAt = payload.settledAt() != null
                            ? payload.settledAt()
                            : (event.timestamp() != null ? event.timestamp() : Instant.now());
                    if (stats.getLastPlayedAt() == null || playedAt.isAfter(stats.getLastPlayedAt())) {
                        stats.setLastPlayedAt(playedAt);
                    }

                    playerStatsRepository.saveAndFlush(stats);
                }
        );
    }

    @Transactional(readOnly = true)
    public List<PlayerStats> getStatsForAccount(UUID accountId) {
        Objects.requireNonNull(accountId, "accountId must not be null");
        return playerStatsRepository.findByAccountIdOrderByGameTypeAsc(accountId);
    }

    private static PlayerStats newStats(GameResolvedPayload payload) {
        PlayerStats stats = new PlayerStats();
        stats.setId(UUID.randomUUID());
        stats.setAccountId(payload.accountId());
        stats.setGameType(payload.gameType());
        return stats;
    }

    private static BigDecimal scaleMoney(BigDecimal value) {
        return value.setScale(4, RoundingMode.HALF_EVEN);
    }
}

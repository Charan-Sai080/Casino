package com.casino.core.event.worker;

import com.casino.core.game.GameType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import org.hibernate.Hibernate;
import org.springframework.data.domain.Persistable;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Aggregated per-account, per-game player statistics read model.
 */
@Entity
@Table(
        name = "player_stats",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_player_stats_account_game",
                columnNames = {"account_id", "game_type"}
        )
)
public class PlayerStats implements Persistable<UUID> {

    private static final BigDecimal ZERO_MONEY = BigDecimal.ZERO.setScale(4, RoundingMode.HALF_EVEN);

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "account_id", nullable = false)
    private UUID accountId;

    @Enumerated(EnumType.STRING)
    @Column(name = "game_type", nullable = false, length = 32)
    private GameType gameType;

    @Column(name = "total_bets", nullable = false)
    private long totalBets;

    @Column(name = "total_wins", nullable = false)
    private long totalWins;

    @Column(name = "total_wagered", nullable = false, precision = 19, scale = 4)
    private BigDecimal totalWagered = ZERO_MONEY;

    @Column(name = "total_payout", nullable = false, precision = 19, scale = 4)
    private BigDecimal totalPayout = ZERO_MONEY;

    @Column(name = "net_profit", nullable = false, precision = 19, scale = 4)
    private BigDecimal netProfit = ZERO_MONEY;

    @Column(name = "biggest_payout", nullable = false, precision = 19, scale = 4)
    private BigDecimal biggestPayout = ZERO_MONEY;

    @Column(name = "last_played_at", nullable = false)
    private Instant lastPlayedAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @Transient
    private boolean isNew = true;

    public PlayerStats() {
    }

    @PostLoad
    @PostPersist
    void markNotNew() {
        this.isNew = false;
    }

    @Override
    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    @Override
    public boolean isNew() {
        return isNew;
    }

    public UUID getAccountId() {
        return accountId;
    }

    public void setAccountId(UUID accountId) {
        this.accountId = accountId;
    }

    public GameType getGameType() {
        return gameType;
    }

    public void setGameType(GameType gameType) {
        this.gameType = gameType;
    }

    public long getTotalBets() {
        return totalBets;
    }

    public void setTotalBets(long totalBets) {
        this.totalBets = totalBets;
    }

    public long getTotalWins() {
        return totalWins;
    }

    public void setTotalWins(long totalWins) {
        this.totalWins = totalWins;
    }

    public BigDecimal getTotalWagered() {
        return totalWagered;
    }

    public void setTotalWagered(BigDecimal totalWagered) {
        this.totalWagered = totalWagered;
    }

    public BigDecimal getTotalPayout() {
        return totalPayout;
    }

    public void setTotalPayout(BigDecimal totalPayout) {
        this.totalPayout = totalPayout;
    }

    public BigDecimal getNetProfit() {
        return netProfit;
    }

    public void setNetProfit(BigDecimal netProfit) {
        this.netProfit = netProfit;
    }

    public BigDecimal getBiggestPayout() {
        return biggestPayout;
    }

    public void setBiggestPayout(BigDecimal biggestPayout) {
        this.biggestPayout = biggestPayout;
    }

    public Instant getLastPlayedAt() {
        return lastPlayedAt;
    }

    public void setLastPlayedAt(Instant lastPlayedAt) {
        this.lastPlayedAt = lastPlayedAt;
    }

    public Long getVersion() {
        return version;
    }

    public void setVersion(Long version) {
        this.version = version;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || Hibernate.getClass(this) != Hibernate.getClass(o)) {
            return false;
        }
        PlayerStats that = (PlayerStats) o;
        return id != null && Objects.equals(id, that.id);
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();
    }
}

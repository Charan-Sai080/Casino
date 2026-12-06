package com.casino.core.game.dice;

import com.casino.core.domain.Account;
import com.casino.core.fairness.GameSeed;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.persistence.UniqueConstraint;
import org.hibernate.annotations.CreationTimestamp;
import org.springframework.data.domain.Persistable;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(
        name = "dice_bets",
        uniqueConstraints = {
                @UniqueConstraint(name = "uq_dice_bets_seed_nonce", columnNames = {"seed_id", "nonce"}),
                @UniqueConstraint(name = "uq_dice_bets_account_idempotency", columnNames = {"account_id", "idempotency_key"})
        },
        indexes = {
                @Index(name = "idx_dice_bets_account_created", columnList = "account_id, created_at")
        }
)
public class DiceBet implements Persistable<UUID> {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "account_id", nullable = false)
    private Account account;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "seed_id", nullable = false)
    private GameSeed seed;

    @Column(name = "bet_amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal betAmount;

    @Column(name = "target", nullable = false, precision = 5, scale = 2)
    private BigDecimal target;

    @Enumerated(EnumType.STRING)
    @Column(name = "condition", nullable = false, length = 10)
    private DiceCondition condition;

    @Column(name = "win_chance", nullable = false, precision = 5, scale = 2)
    private BigDecimal winChance;

    @Column(name = "multiplier", nullable = false, precision = 10, scale = 4)
    private BigDecimal multiplier;

    @Column(name = "roll_result", nullable = false, precision = 5, scale = 2)
    private BigDecimal rollResult;

    @Column(name = "payout", nullable = false, precision = 19, scale = 4)
    private BigDecimal payout;

    @Column(name = "won", nullable = false)
    private boolean won;

    @Column(name = "server_seed_hash", nullable = false, length = 64)
    private String serverSeedHash;

    @Column(name = "client_seed", nullable = false, length = 64)
    private String clientSeed;

    @Column(name = "nonce", nullable = false)
    private long nonce;

    @Column(name = "idempotency_key", length = 128)
    private String idempotencyKey;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Transient
    private boolean isNew = true;

    public DiceBet() {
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

    public Account getAccount() {
        return account;
    }

    public void setAccount(Account account) {
        this.account = account;
    }

    public GameSeed getSeed() {
        return seed;
    }

    public void setSeed(GameSeed seed) {
        this.seed = seed;
    }

    public BigDecimal getBetAmount() {
        return betAmount;
    }

    public void setBetAmount(BigDecimal betAmount) {
        this.betAmount = betAmount;
    }

    public BigDecimal getTarget() {
        return target;
    }

    public void setTarget(BigDecimal target) {
        this.target = target;
    }

    public DiceCondition getCondition() {
        return condition;
    }

    public void setCondition(DiceCondition condition) {
        this.condition = condition;
    }

    public BigDecimal getWinChance() {
        return winChance;
    }

    public void setWinChance(BigDecimal winChance) {
        this.winChance = winChance;
    }

    public BigDecimal getMultiplier() {
        return multiplier;
    }

    public void setMultiplier(BigDecimal multiplier) {
        this.multiplier = multiplier;
    }

    public BigDecimal getRollResult() {
        return rollResult;
    }

    public void setRollResult(BigDecimal rollResult) {
        this.rollResult = rollResult;
    }

    public BigDecimal getPayout() {
        return payout;
    }

    public void setPayout(BigDecimal payout) {
        this.payout = payout;
    }

    public boolean isWon() {
        return won;
    }

    public void setWon(boolean won) {
        this.won = won;
    }

    public String getServerSeedHash() {
        return serverSeedHash;
    }

    public void setServerSeedHash(String serverSeedHash) {
        this.serverSeedHash = serverSeedHash;
    }

    public String getClientSeed() {
        return clientSeed;
    }

    public void setClientSeed(String clientSeed) {
        this.clientSeed = clientSeed;
    }

    public long getNonce() {
        return nonce;
    }

    public void setNonce(long nonce) {
        this.nonce = nonce;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public void setIdempotencyKey(String idempotencyKey) {
        this.idempotencyKey = idempotencyKey;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof DiceBet other)) {
            return false;
        }
        return id != null && Objects.equals(id, other.id);
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();
    }
}

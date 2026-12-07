package com.casino.core.game.blackjack;

import com.casino.core.domain.Account;
import com.casino.core.fairness.GameSeed;
import com.casino.core.game.card.Card;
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
import jakarta.persistence.Version;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import org.springframework.data.domain.Persistable;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Authoritative persisted state and provably fair audit record for a single Blackjack round.
 */
@Entity
@Table(
        name = "blackjack_rounds",
        uniqueConstraints = {
                @UniqueConstraint(name = "uq_blackjack_rounds_seed_nonce", columnNames = {"seed_id", "nonce"}),
                @UniqueConstraint(name = "uq_blackjack_rounds_account_idempotency", columnNames = {"account_id", "idempotency_key"})
        },
        indexes = {
                @Index(name = "idx_blackjack_rounds_account_state", columnList = "account_id, state"),
                @Index(name = "idx_blackjack_rounds_account_created", columnList = "account_id, created_at")
        }
)
public class BlackjackRound implements Persistable<UUID> {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "account_id", nullable = false)
    private Account account;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "seed_id", nullable = false)
    private GameSeed seed;

    @Column(name = "initial_bet", nullable = false, precision = 19, scale = 4)
    private BigDecimal initialBet;

    @Column(name = "total_bet", nullable = false, precision = 19, scale = 4)
    private BigDecimal totalBet;

    @Column(name = "payout", nullable = false, precision = 19, scale = 4)
    private BigDecimal payout;

    @Column(name = "doubled", nullable = false)
    private boolean doubled;

    @Column(name = "split", nullable = false)
    private boolean split;

    @Column(name = "split_doubled", nullable = false)
    private boolean splitDoubled;

    @Column(name = "active_hand_index", nullable = false)
    private int activeHandIndex;

    @Column(name = "split_player_cards", nullable = false, length = 256)
    private String splitPlayerCards = "";

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 24)
    private BlackjackState state;

    @Enumerated(EnumType.STRING)
    @Column(name = "outcome", length = 24)
    private BlackjackOutcome outcome;

    @Column(name = "deck_cards", nullable = false, length = 256)
    private String deckCards;

    @Column(name = "next_draw_index", nullable = false)
    private int nextDrawIndex;

    @Column(name = "player_cards", nullable = false, length = 256)
    private String playerCards;

    @Column(name = "dealer_cards", nullable = false, length = 256)
    private String dealerCards;

    @Column(name = "action_history", nullable = false, length = 512)
    private String actionHistory = "";

    @Column(name = "action_count", nullable = false)
    private int actionCount;

    @Column(name = "server_seed_hash", nullable = false, length = 64)
    private String serverSeedHash;

    @Column(name = "client_seed", nullable = false, length = 64)
    private String clientSeed;

    @Column(name = "nonce", nullable = false)
    private long nonce;

    @Column(name = "idempotency_key", length = 128)
    private String idempotencyKey;

    @Column(name = "last_action_idempotency_key", length = 128)
    private String lastActionIdempotencyKey;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Transient
    private boolean isNew = true;

    public BlackjackRound() {
    }

    @PostLoad
    @PostPersist
    public void markNotNew() {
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

    public BigDecimal getInitialBet() {
        return initialBet;
    }

    public void setInitialBet(BigDecimal initialBet) {
        this.initialBet = initialBet;
    }

    public BigDecimal getTotalBet() {
        return totalBet;
    }

    public void setTotalBet(BigDecimal totalBet) {
        this.totalBet = totalBet;
    }

    public BigDecimal getPayout() {
        return payout;
    }

    public void setPayout(BigDecimal payout) {
        this.payout = payout;
    }

    public boolean isDoubled() {
        return doubled;
    }

    public void setDoubled(boolean doubled) {
        this.doubled = doubled;
    }

    public boolean isSplit() {
        return split;
    }

    public void setSplit(boolean split) {
        this.split = split;
    }

    public boolean isSplitDoubled() {
        return splitDoubled;
    }

    public void setSplitDoubled(boolean splitDoubled) {
        this.splitDoubled = splitDoubled;
    }

    public int getActiveHandIndex() {
        return activeHandIndex;
    }

    public void setActiveHandIndex(int activeHandIndex) {
        this.activeHandIndex = activeHandIndex;
    }

    public String getSplitPlayerCards() {
        return splitPlayerCards;
    }

    public void setSplitPlayerCards(String splitPlayerCards) {
        this.splitPlayerCards = splitPlayerCards != null ? splitPlayerCards : "";
    }

    public BlackjackState getState() {
        return state;
    }

    public void setState(BlackjackState state) {
        this.state = state;
    }

    public BlackjackOutcome getOutcome() {
        return outcome;
    }

    public void setOutcome(BlackjackOutcome outcome) {
        this.outcome = outcome;
    }

    public String getDeckCards() {
        return deckCards;
    }

    public void setDeckCards(String deckCards) {
        this.deckCards = deckCards;
    }

    public int getNextDrawIndex() {
        return nextDrawIndex;
    }

    public void setNextDrawIndex(int nextDrawIndex) {
        this.nextDrawIndex = nextDrawIndex;
    }

    public String getPlayerCards() {
        return playerCards;
    }

    public void setPlayerCards(String playerCards) {
        this.playerCards = playerCards;
    }

    public String getDealerCards() {
        return dealerCards;
    }

    public void setDealerCards(String dealerCards) {
        this.dealerCards = dealerCards;
    }

    public String getActionHistory() {
        return actionHistory;
    }

    public void setActionHistory(String actionHistory) {
        this.actionHistory = actionHistory != null ? actionHistory : "";
    }

    public int getActionCount() {
        return actionCount;
    }

    public void setActionCount(int actionCount) {
        this.actionCount = actionCount;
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

    public String getLastActionIdempotencyKey() {
        return lastActionIdempotencyKey;
    }

    public void setLastActionIdempotencyKey(String lastActionIdempotencyKey) {
        this.lastActionIdempotencyKey = lastActionIdempotencyKey;
    }

    public Long getVersion() {
        return version;
    }

    public void setVersion(Long version) {
        this.version = version;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }

    public void setCompletedAt(Instant completedAt) {
        this.completedAt = completedAt;
    }

    public List<Card> getDeckCardList() {
        return deserializeCards(deckCards);
    }

    public void setDeckCardList(List<Card> cards) {
        this.deckCards = serializeCards(cards);
    }

    public List<Card> getPlayerCardList() {
        return deserializeCards(playerCards);
    }

    public void setPlayerCardList(List<Card> cards) {
        this.playerCards = serializeCards(cards);
    }

    public List<Card> getSplitPlayerCardList() {
        return deserializeCards(splitPlayerCards);
    }

    public void setSplitPlayerCardList(List<Card> cards) {
        this.splitPlayerCards = serializeCards(cards);
    }

    public List<Card> getDealerCardList() {
        return deserializeCards(dealerCards);
    }

    public void setDealerCardList(List<Card> cards) {
        this.dealerCards = serializeCards(cards);
    }

    public List<BlackjackAction> getActionHistoryList() {
        return deserializeActions(actionHistory);
    }

    public void setActionHistoryList(List<BlackjackAction> actions) {
        this.actionHistory = serializeActions(actions);
    }

    public static String serializeCards(List<Card> cards) {
        if (cards == null || cards.isEmpty()) {
            return "";
        }
        return cards.stream()
                .map(Card::code)
                .collect(Collectors.joining(","));
    }

    public static List<Card> deserializeCards(String serialized) {
        if (serialized == null || serialized.isBlank()) {
            return List.of();
        }
        return Arrays.stream(serialized.split(","))
                .map(String::trim)
                .filter(token -> !token.isEmpty())
                .map(Card::fromCode)
                .toList();
    }

    public static String serializeActions(List<BlackjackAction> actions) {
        if (actions == null || actions.isEmpty()) {
            return "";
        }
        return actions.stream()
                .map(Enum::name)
                .collect(Collectors.joining(","));
    }

    public static List<BlackjackAction> deserializeActions(String serialized) {
        if (serialized == null || serialized.isBlank()) {
            return List.of();
        }
        return Arrays.stream(serialized.split(","))
                .map(String::trim)
                .filter(token -> !token.isEmpty())
                .map(BlackjackAction::valueOf)
                .toList();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof BlackjackRound other)) {
            return false;
        }
        return id != null && Objects.equals(id, other.id);
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();
    }
}

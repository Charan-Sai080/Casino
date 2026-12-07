package com.casino.core.game.blackjack.dto;

import com.casino.core.game.blackjack.BlackjackAction;
import com.casino.core.game.blackjack.BlackjackHandEvaluator;
import com.casino.core.game.blackjack.BlackjackOutcome;
import com.casino.core.game.blackjack.BlackjackRound;
import com.casino.core.game.blackjack.BlackjackState;
import com.casino.core.game.card.Card;
import com.casino.core.game.card.CardView;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Client-facing Blackjack round snapshot that never exposes the shuffled deck and masks
 * the dealer's hole card until the round reaches {@link BlackjackState#COMPLETED}.
 */
public record BlackjackRoundView(
        UUID roundId,
        BlackjackState state,
        BlackjackOutcome outcome,
        BigDecimal initialBet,
        BigDecimal totalBet,
        BigDecimal payout,
        boolean doubled,
        BigDecimal newBalance,
        List<CardView> playerCards,
        int playerScore,
        List<CardView> dealerCards,
        int dealerScore,
        List<BlackjackAction> actions,
        boolean canHit,
        boolean canStand,
        boolean canDoubleDown,
        String serverSeedHash,
        String clientSeed,
        long nonce,
        Instant createdAt,
        Instant completedAt
) {

    public static BlackjackRoundView from(BlackjackRound round, BigDecimal newBalance) {
        if (round == null) {
            throw new IllegalArgumentException("round must not be null");
        }

        List<Card> playerCardList = round.getPlayerCardList();
        List<Card> dealerCardList = round.getDealerCardList();
        List<BlackjackAction> actionList = round.getActionHistoryList();

        List<CardView> playerCardViews = playerCardList.stream()
                .map(CardView::visible)
                .toList();
        int playerScore = BlackjackHandEvaluator.calculateScore(playerCardList);

        boolean completed = round.getState() == BlackjackState.COMPLETED;
        List<CardView> dealerCardViews;
        int dealerScore;
        if (completed) {
            dealerCardViews = dealerCardList.stream()
                    .map(CardView::visible)
                    .toList();
            dealerScore = BlackjackHandEvaluator.calculateScore(dealerCardList);
        } else if (dealerCardList.isEmpty()) {
            dealerCardViews = List.of();
            dealerScore = 0;
        } else {
            Card upcard = dealerCardList.get(0);
            dealerCardViews = List.of(CardView.visible(upcard), CardView.hiddenCard());
            dealerScore = BlackjackHandEvaluator.calculateScore(List.of(upcard));
        }

        boolean playerTurn = round.getState() == BlackjackState.PLAYER_TURN;
        boolean canHit = playerTurn;
        boolean canStand = playerTurn;
        boolean canDoubleDown = playerTurn && playerCardList.size() == 2 && !round.isDoubled();

        return new BlackjackRoundView(
                round.getId(),
                round.getState(),
                round.getOutcome(),
                round.getInitialBet(),
                round.getTotalBet(),
                round.getPayout(),
                round.isDoubled(),
                newBalance,
                playerCardViews,
                playerScore,
                dealerCardViews,
                dealerScore,
                actionList,
                canHit,
                canStand,
                canDoubleDown,
                round.getServerSeedHash(),
                round.getClientSeed(),
                round.getNonce(),
                round.getCreatedAt(),
                round.getCompletedAt()
        );
    }
}

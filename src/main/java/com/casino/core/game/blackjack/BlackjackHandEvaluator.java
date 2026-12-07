package com.casino.core.game.blackjack;

import com.casino.core.game.card.Card;
import com.casino.core.game.card.Rank;

import java.util.List;

/**
 * Pure utility for standard Blackjack hand scoring, soft-Ace detection, natural Blackjack, and bust checks.
 */
public final class BlackjackHandEvaluator {

    private static final int BLACKJACK_SCORE = 21;
    private static final int NATURAL_HAND_SIZE = 2;

    private BlackjackHandEvaluator() {
    }

    /**
     * Evaluates the optimal Blackjack score for a hand, counting Aces as 11 unless doing so causes a bust,
     * in which case Aces are demoted to 1 as needed.
     */
    public static int calculateScore(List<Card> cards) {
        return evaluate(cards).score();
    }

    /**
     * Returns {@code true} if the hand contains at least one Ace still valued at 11.
     */
    public static boolean isSoft(List<Card> cards) {
        return evaluate(cards).soft();
    }

    /**
     * Returns {@code true} if the hand is a natural 2-card Blackjack (exact 21 in 2 cards).
     */
    public static boolean isBlackjack(List<Card> cards) {
        if (cards == null) {
            throw new IllegalArgumentException("cards must not be null");
        }
        return cards.size() == NATURAL_HAND_SIZE && calculateScore(cards) == BLACKJACK_SCORE;
    }

    /**
     * Returns {@code true} if the hand's optimal score exceeds 21.
     */
    public static boolean isBust(List<Card> cards) {
        return calculateScore(cards) > BLACKJACK_SCORE;
    }

    /**
     * Returns {@code true} if a 2-card hand has equal Blackjack point values and can be split.
     */
    public static boolean canSplit(List<Card> cards) {
        if (cards == null || cards.size() != NATURAL_HAND_SIZE) {
            return false;
        }
        return cardPointValue(cards.get(0)) == cardPointValue(cards.get(1));
    }

    private static int cardPointValue(Card card) {
        return switch (card.rank()) {
            case TWO -> 2;
            case THREE -> 3;
            case FOUR -> 4;
            case FIVE -> 5;
            case SIX -> 6;
            case SEVEN -> 7;
            case EIGHT -> 8;
            case NINE -> 9;
            case TEN, JACK, QUEEN, KING -> 10;
            case ACE -> 11;
        };
    }

    private static HandEvaluation evaluate(List<Card> cards) {
        if (cards == null) {
            throw new IllegalArgumentException("cards must not be null");
        }
        if (cards.isEmpty()) {
            return new HandEvaluation(0, false);
        }

        int total = 0;
        int acesAsEleven = 0;

        for (Card card : cards) {
            if (card == null) {
                throw new IllegalArgumentException("cards must not contain null elements");
            }
            Rank rank = card.rank();
            switch (rank) {
                case TWO -> total += 2;
                case THREE -> total += 3;
                case FOUR -> total += 4;
                case FIVE -> total += 5;
                case SIX -> total += 6;
                case SEVEN -> total += 7;
                case EIGHT -> total += 8;
                case NINE -> total += 9;
                case TEN, JACK, QUEEN, KING -> total += 10;
                case ACE -> {
                    total += 11;
                    acesAsEleven++;
                }
            }
        }

        while (total > BLACKJACK_SCORE && acesAsEleven > 0) {
            total -= 10;
            acesAsEleven--;
        }

        return new HandEvaluation(total, acesAsEleven > 0);
    }

    private record HandEvaluation(int score, boolean soft) {
    }
}

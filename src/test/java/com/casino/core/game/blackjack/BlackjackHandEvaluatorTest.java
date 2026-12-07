package com.casino.core.game.blackjack;

import com.casino.core.game.card.Card;
import com.casino.core.game.card.Rank;
import com.casino.core.game.card.Suit;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlackjackHandEvaluatorTest {

    @Test
    void calculatesStandardNumericAndFaceCardTotals() {
        List<Card> hand = List.of(card(Rank.SEVEN, Suit.CLUBS), card(Rank.KING, Suit.HEARTS), card(Rank.THREE, Suit.SPADES));

        assertEquals(20, BlackjackHandEvaluator.calculateScore(hand));
        assertFalse(BlackjackHandEvaluator.isSoft(hand));
        assertFalse(BlackjackHandEvaluator.isBlackjack(hand));
        assertFalse(BlackjackHandEvaluator.isBust(hand));
    }

    @Test
    void detectsSoftHandsAndDemotesAcesWhenExceedingTwentyOne() {
        List<Card> softSeventeen = List.of(card(Rank.ACE, Suit.SPADES), card(Rank.SIX, Suit.DIAMONDS));
        assertEquals(17, BlackjackHandEvaluator.calculateScore(softSeventeen));
        assertTrue(BlackjackHandEvaluator.isSoft(softSeventeen));

        List<Card> hardSeventeenAfterHit = List.of(
                card(Rank.ACE, Suit.SPADES),
                card(Rank.SIX, Suit.DIAMONDS),
                card(Rank.QUEEN, Suit.CLUBS)
        );
        assertEquals(17, BlackjackHandEvaluator.calculateScore(hardSeventeenAfterHit));
        assertFalse(BlackjackHandEvaluator.isSoft(hardSeventeenAfterHit));
    }

    @Test
    void handlesMultipleAcesWithPartialAndFullDemotion() {
        List<Card> twoAces = List.of(card(Rank.ACE, Suit.CLUBS), card(Rank.ACE, Suit.HEARTS));
        assertEquals(12, BlackjackHandEvaluator.calculateScore(twoAces));
        assertTrue(BlackjackHandEvaluator.isSoft(twoAces));

        List<Card> softTwentyOneMultiAce = List.of(
                card(Rank.ACE, Suit.CLUBS),
                card(Rank.ACE, Suit.HEARTS),
                card(Rank.NINE, Suit.SPADES)
        );
        assertEquals(21, BlackjackHandEvaluator.calculateScore(softTwentyOneMultiAce));
        assertTrue(BlackjackHandEvaluator.isSoft(softTwentyOneMultiAce));
        assertFalse(BlackjackHandEvaluator.isBlackjack(softTwentyOneMultiAce));

        List<Card> hardTwentyOneMultiAce = List.of(
                card(Rank.ACE, Suit.CLUBS),
                card(Rank.ACE, Suit.HEARTS),
                card(Rank.NINE, Suit.SPADES),
                card(Rank.KING, Suit.DIAMONDS)
        );
        assertEquals(21, BlackjackHandEvaluator.calculateScore(hardTwentyOneMultiAce));
        assertFalse(BlackjackHandEvaluator.isSoft(hardTwentyOneMultiAce));

        List<Card> bustedMultiAce = List.of(
                card(Rank.ACE, Suit.CLUBS),
                card(Rank.ACE, Suit.HEARTS),
                card(Rank.TEN, Suit.SPADES),
                card(Rank.KING, Suit.DIAMONDS)
        );
        assertEquals(22, BlackjackHandEvaluator.calculateScore(bustedMultiAce));
        assertFalse(BlackjackHandEvaluator.isSoft(bustedMultiAce));
        assertTrue(BlackjackHandEvaluator.isBust(bustedMultiAce));
    }

    @Test
    void distinguishesNaturalBlackjackFromMultiCardTwentyOne() {
        List<Card> natural = List.of(card(Rank.ACE, Suit.SPADES), card(Rank.JACK, Suit.CLUBS));
        assertEquals(21, BlackjackHandEvaluator.calculateScore(natural));
        assertTrue(BlackjackHandEvaluator.isBlackjack(natural));
        assertTrue(BlackjackHandEvaluator.isSoft(natural));

        List<Card> threeCardTwentyOne = List.of(
                card(Rank.SEVEN, Suit.CLUBS),
                card(Rank.SEVEN, Suit.DIAMONDS),
                card(Rank.SEVEN, Suit.HEARTS)
        );
        assertEquals(21, BlackjackHandEvaluator.calculateScore(threeCardTwentyOne));
        assertFalse(BlackjackHandEvaluator.isBlackjack(threeCardTwentyOne));
        assertFalse(BlackjackHandEvaluator.isSoft(threeCardTwentyOne));
    }

    @Test
    void handlesEmptyAndRejectsNullInputs() {
        assertEquals(0, BlackjackHandEvaluator.calculateScore(List.of()));
        assertFalse(BlackjackHandEvaluator.isSoft(List.of()));
        assertFalse(BlackjackHandEvaluator.isBlackjack(List.of()));
        assertFalse(BlackjackHandEvaluator.isBust(List.of()));

        assertThrows(IllegalArgumentException.class, () -> BlackjackHandEvaluator.calculateScore(null));
        assertThrows(IllegalArgumentException.class, () -> BlackjackHandEvaluator.isSoft(null));
        assertThrows(IllegalArgumentException.class, () -> BlackjackHandEvaluator.isBlackjack(null));
        assertThrows(IllegalArgumentException.class, () -> BlackjackHandEvaluator.isBust(null));
        assertThrows(IllegalArgumentException.class,
                () -> BlackjackHandEvaluator.calculateScore(Arrays.asList(card(Rank.ACE, Suit.SPADES), null)));
    }

    private static Card card(Rank rank, Suit suit) {
        return new Card(rank, suit);
    }
}

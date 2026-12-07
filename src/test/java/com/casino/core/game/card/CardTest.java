package com.casino.core.game.card;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CardTest {

    @Test
    void roundTripsAll52CardsThroughCodes() {
        Set<String> codes = new HashSet<>();
        for (Suit suit : Suit.values()) {
            for (Rank rank : Rank.values()) {
                Card card = new Card(rank, suit);
                String code = card.code();
                assertEquals(2, code.length());
                assertTrue(codes.add(code), "Duplicate card code: " + code);

                Card parsed = Card.fromCode(code);
                assertEquals(card, parsed);
                assertEquals(card, Card.fromCode("  " + code + "  "));
            }
        }
        assertEquals(52, codes.size());
        assertEquals("AS", new Card(Rank.ACE, Suit.SPADES).code());
        assertEquals("TD", new Card(Rank.TEN, Suit.DIAMONDS).code());
    }

    @Test
    void rejectsNullComponentsAndInvalidCodes() {
        assertThrows(IllegalArgumentException.class, () -> new Card(null, Suit.SPADES));
        assertThrows(IllegalArgumentException.class, () -> new Card(Rank.ACE, null));

        assertThrows(IllegalArgumentException.class, () -> Card.fromCode(null));
        assertThrows(IllegalArgumentException.class, () -> Card.fromCode(""));
        assertThrows(IllegalArgumentException.class, () -> Card.fromCode("   "));
        assertThrows(IllegalArgumentException.class, () -> Card.fromCode("A"));
        assertThrows(IllegalArgumentException.class, () -> Card.fromCode("ASH"));
        assertThrows(IllegalArgumentException.class, () -> Card.fromCode("1S"));
        assertThrows(IllegalArgumentException.class, () -> Card.fromCode("AX"));
        assertThrows(IllegalArgumentException.class, () -> Card.fromCode("as"));
        assertThrows(IllegalArgumentException.class, () -> Suit.fromCode('X'));
        assertThrows(IllegalArgumentException.class, () -> Rank.fromCode('1'));
    }

    @Test
    void cardViewSupportsVisibleAndHiddenRepresentations() {
        Card card = new Card(Rank.KING, Suit.HEARTS);
        CardView visible = CardView.visible(card);
        assertEquals("KH", visible.code());
        assertEquals(Rank.KING, visible.rank());
        assertEquals(Suit.HEARTS, visible.suit());
        assertFalse(visible.hidden());

        CardView hidden = CardView.hiddenCard();
        assertEquals("??", hidden.code());
        assertNull(hidden.rank());
        assertNull(hidden.suit());
        assertTrue(hidden.hidden());

        assertThrows(IllegalArgumentException.class, () -> CardView.visible(null));
        assertThrows(IllegalArgumentException.class, () -> new CardView(null, null, null, true));
        assertThrows(IllegalArgumentException.class, () -> new CardView("AS", null, null, true));
        assertThrows(IllegalArgumentException.class, () -> new CardView("?", null, null, true));
        assertThrows(IllegalArgumentException.class, () -> new CardView("??", Rank.ACE, Suit.SPADES, true));
        assertThrows(IllegalArgumentException.class, () -> new CardView("AS", null, Suit.SPADES, false));
        assertThrows(IllegalArgumentException.class, () -> new CardView("KH", Rank.ACE, Suit.SPADES, false));
        assertThrows(IllegalArgumentException.class, () -> new CardView("??", Rank.ACE, Suit.SPADES, false));
    }
}

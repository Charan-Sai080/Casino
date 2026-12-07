package com.casino.core.game.card;

/**
 * Client-facing representation of a playing card supporting redacted hidden cards (e.g. dealer hole card).
 */
public record CardView(String code, Rank rank, Suit suit, boolean hidden) {

    public static final String HIDDEN_CODE = "??";

    public CardView {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("code must not be null or blank");
        }
        if (hidden) {
            if (!HIDDEN_CODE.equals(code)) {
                throw new IllegalArgumentException("hidden card code must be " + HIDDEN_CODE);
            }
            if (rank != null || suit != null) {
                throw new IllegalArgumentException("hidden card must not expose rank or suit");
            }
        } else {
            if (rank == null || suit == null) {
                throw new IllegalArgumentException("visible card must have non-null rank and suit");
            }
            if (!code.equals("" + rank.code() + suit.code())) {
                throw new IllegalArgumentException("visible card code must match rank and suit");
            }
        }
    }

    public static CardView visible(Card card) {
        if (card == null) {
            throw new IllegalArgumentException("card must not be null");
        }
        return new CardView(card.code(), card.rank(), card.suit(), false);
    }

    public static CardView hiddenCard() {
        return new CardView(HIDDEN_CODE, null, null, true);
    }
}

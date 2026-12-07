package com.casino.core.game.card;

/**
 * Immutable playing card backed by {@link Rank} and {@link Suit} with 2-character compact codes (e.g. {@code "AS"}, {@code "TD"}).
 */
public record Card(Rank rank, Suit suit) {

    public Card {
        if (rank == null) {
            throw new IllegalArgumentException("rank must not be null");
        }
        if (suit == null) {
            throw new IllegalArgumentException("suit must not be null");
        }
    }

    public String code() {
        return "" + rank.code() + suit.code();
    }

    public static Card fromCode(String code) {
        if (code == null) {
            throw new IllegalArgumentException("card code must not be null");
        }
        String trimmed = code.trim();
        if (trimmed.length() != 2) {
            throw new IllegalArgumentException("card code must be exactly 2 characters: " + code);
        }
        Rank rank = Rank.fromCode(trimmed.charAt(0));
        Suit suit = Suit.fromCode(trimmed.charAt(1));
        return new Card(rank, suit);
    }
}

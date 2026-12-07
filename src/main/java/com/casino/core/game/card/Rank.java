package com.casino.core.game.card;

/**
 * Standard 13-rank playing card ranks with compact 1-character serialization codes.
 */
public enum Rank {
    TWO('2'),
    THREE('3'),
    FOUR('4'),
    FIVE('5'),
    SIX('6'),
    SEVEN('7'),
    EIGHT('8'),
    NINE('9'),
    TEN('T'),
    JACK('J'),
    QUEEN('Q'),
    KING('K'),
    ACE('A');

    private final char code;

    Rank(char code) {
        this.code = code;
    }

    public char code() {
        return code;
    }

    public static Rank fromCode(char code) {
        for (Rank rank : values()) {
            if (rank.code == code) {
                return rank;
            }
        }
        throw new IllegalArgumentException("Invalid rank code: " + code);
    }
}

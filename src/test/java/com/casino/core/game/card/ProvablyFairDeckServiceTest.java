package com.casino.core.game.card;

import com.casino.core.fairness.ProvablyFairService;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ProvablyFairDeckServiceTest {

    private final ProvablyFairDeckService deckService = new ProvablyFairDeckService(new ProvablyFairService());

    @Test
    void shuffleDeckContainsAll52UniqueCardsAndIsUnmodifiable() {
        List<Card> deck = deckService.shuffleDeck("server-seed-123", "client-seed-abc", 1L);

        assertEquals(52, deck.size());
        assertEquals(52, new HashSet<>(deck).size());
        assertThrows(UnsupportedOperationException.class, () -> deck.remove(0));

        List<String> codes = deckService.shuffleDeckCodes("server-seed-123", "client-seed-abc", 1L);
        assertEquals(52, codes.size());
        assertEquals(deck.stream().map(Card::code).toList(), codes);
        assertEquals(52, Set.copyOf(codes).size());
    }

    @Test
    void shuffleDeckIsDeterministicForSameInputs() {
        List<Card> first = deckService.shuffleDeck("server-seed-xyz", "player-seed-42", 7L);
        List<Card> second = deckService.shuffleDeck("server-seed-xyz", "player-seed-42", 7L);

        assertEquals(first, second);
    }

    @Test
    void shuffleDeckVariesAcrossNoncesAndSeeds() {
        List<Card> base = deckService.shuffleDeck("server-seed-1", "client-seed-1", 0L);
        List<Card> nextNonce = deckService.shuffleDeck("server-seed-1", "client-seed-1", 1L);
        List<Card> otherClient = deckService.shuffleDeck("server-seed-1", "client-seed-2", 0L);
        List<Card> otherServer = deckService.shuffleDeck("server-seed-2", "client-seed-1", 0L);

        assertNotEquals(base, nextNonce);
        assertNotEquals(base, otherClient);
        assertNotEquals(base, otherServer);
    }

    @Test
    void shuffleDeckRejectsInvalidSeedsOrNegativeNonce() {
        assertThrows(IllegalArgumentException.class, () -> deckService.shuffleDeck(null, "client", 0L));
        assertThrows(IllegalArgumentException.class, () -> deckService.shuffleDeck("  ", "client", 0L));
        assertThrows(IllegalArgumentException.class, () -> deckService.shuffleDeck("server", null, 0L));
        assertThrows(IllegalArgumentException.class, () -> deckService.shuffleDeck("server", "", 0L));
        assertThrows(IllegalArgumentException.class, () -> deckService.shuffleDeck("server", "client", -1L));
    }
}

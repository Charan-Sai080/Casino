package com.casino.core.game.card;

import com.casino.core.fairness.ProvablyFairService;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Deterministic provably fair 52-card Fisher-Yates deck shuffler backed by {@link ProvablyFairService}.
 */
@Service
public class ProvablyFairDeckService {

    private static final List<Card> CANONICAL_DECK = buildCanonicalDeck();

    private final ProvablyFairService provablyFairService;

    public ProvablyFairDeckService(ProvablyFairService provablyFairService) {
        this.provablyFairService = provablyFairService;
    }

    /**
     * Produces a deterministic, unmodifiable 52-card permutation using Fisher-Yates shuffle
     * driven by {@link ProvablyFairService#deriveUniformInt(String, String, long, int, int)}.
     */
    public List<Card> shuffleDeck(String serverSeed, String clientSeed, long nonce) {
        List<Card> deck = new ArrayList<>(CANONICAL_DECK);
        int drawIndex = 0;
        for (int i = deck.size() - 1; i >= 1; i--) {
            int j = provablyFairService.deriveUniformInt(serverSeed, clientSeed, nonce, drawIndex++, i + 1);
            Collections.swap(deck, i, j);
        }
        return List.copyOf(deck);
    }

    /**
     * Produces the 52-card shuffled deck serialized as 2-character card codes.
     */
    public List<String> shuffleDeckCodes(String serverSeed, String clientSeed, long nonce) {
        return shuffleDeck(serverSeed, clientSeed, nonce).stream()
                .map(Card::code)
                .toList();
    }

    private static List<Card> buildCanonicalDeck() {
        List<Card> cards = new ArrayList<>(Suit.values().length * Rank.values().length);
        for (Suit suit : Suit.values()) {
            for (Rank rank : Rank.values()) {
                cards.add(new Card(rank, suit));
            }
        }
        return List.copyOf(cards);
    }
}

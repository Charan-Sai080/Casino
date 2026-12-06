package com.casino.core.fairness;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProvablyFairServiceTest {

    private final ProvablyFairService service = new ProvablyFairService();

    @Test
    void generateServerSeedReturnsDistinct64CharLowercaseHexStrings() {
        Set<String> generated = new HashSet<>();
        for (int i = 0; i < 100; i++) {
            String seed = service.generateServerSeed();
            assertEquals(64, seed.length());
            assertTrue(seed.matches("^[0-9a-f]{64}$"), "Expected 64-char lowercase hex, got: " + seed);
            generated.add(seed);
        }
        assertEquals(100, generated.size());
    }

    @Test
    void hashSeedMatchesKnownSha256TestVector() {
        String digest = service.hashSeed("abc");
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", digest);
    }

    @Test
    void computeHmacHexMatchesKnownVectors() {
        String hmac = service.computeHmacHex("server-seed-123", "client-seed-abc", 0L);
        assertEquals("9f99b467df3190fde9c33d003b2b6ead1c83dfaea5b846dc28efd3f3534cdecd", hmac);

        String cursorHmac = service.computeHmacHex("server-seed-123", "client-seed-abc", 5L, 2);
        assertEquals("fd99bd8719419fd856f668fbeaf6d573f6fd4ec522b3afd7129a5da4de41fb8e", cursorHmac);

        assertNotEquals(hmac, cursorHmac);
    }

    @Test
    void deriveDiceRollIsDeterministicAndMatchesVector() {
        String serverSeed = "server-seed-123";
        String clientSeed = "client-seed-abc";

        BigDecimal first = service.deriveDiceRoll(serverSeed, clientSeed, 0L);
        BigDecimal second = service.deriveDiceRoll(serverSeed, clientSeed, 0L);

        assertEquals(first, second);
        assertEquals(new BigDecimal("62.34"), first);
        assertEquals(2, first.scale());
    }

    @Test
    void deriveUniformFloatAndDiceRollHandleAllZerosAndAllFsEdgeValues() {
        String allZerosHex = "0".repeat(64);
        assertEquals(0.0d, service.deriveUniformFloat(allZerosHex, 0));
        assertEquals(0.0d, service.deriveUniformFloat(allZerosHex, 7));
        assertEquals(new BigDecimal("0.00"), service.deriveDiceRoll(allZerosHex));

        String allFsHex = "f".repeat(64);
        double maxFloat = service.deriveUniformFloat(allFsHex, 0);
        assertTrue(maxFloat >= 0.0d && maxFloat < 1.0d);
        assertEquals(new BigDecimal("99.99"), service.deriveDiceRoll(allFsHex));
    }

    @Test
    void validationRejectsInvalidInputsWithIllegalArgumentException() {
        assertThrows(IllegalArgumentException.class, () -> service.hashSeed(null));
        assertThrows(IllegalArgumentException.class, () -> service.hashSeed("   "));

        assertThrows(IllegalArgumentException.class, () -> service.computeHmacHex(null, "client", 0));
        assertThrows(IllegalArgumentException.class, () -> service.computeHmacHex("", "client", 0));
        assertThrows(IllegalArgumentException.class, () -> service.computeHmacHex("server", null, 0));
        assertThrows(IllegalArgumentException.class, () -> service.computeHmacHex("server", "  ", 0));
        assertThrows(IllegalArgumentException.class, () -> service.computeHmacHex("server", "client", -1));
        assertThrows(IllegalArgumentException.class, () -> service.computeHmacHex("server", "client", 0, -1));

        String validHex = "a".repeat(64);
        assertThrows(IllegalArgumentException.class, () -> service.deriveUniformFloat(null, 0));
        assertThrows(IllegalArgumentException.class, () -> service.deriveUniformFloat("abc", 0));
        assertThrows(IllegalArgumentException.class, () -> service.deriveUniformFloat("z".repeat(64), 0));
        assertThrows(IllegalArgumentException.class, () -> service.deriveUniformFloat(validHex, -1));
        assertThrows(IllegalArgumentException.class, () -> service.deriveUniformFloat(validHex, 8));

        assertThrows(IllegalArgumentException.class, () -> service.deriveUniformInt("server", "client", 0, -1, 37));
        assertThrows(IllegalArgumentException.class, () -> service.deriveUniformInt("server", "client", 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> service.deriveUniformInt("server", "client", 0, 0, -5));
    }

    @Test
    void tenThousandSimulatedDiceRollsAreWithinBoundsAndUnbiased() {
        String serverSeed = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90";
        String clientSeed = "player-verification-seed";

        BigDecimal min = new BigDecimal("0.00");
        BigDecimal max = new BigDecimal("99.99");
        double sum = 0.0d;

        for (long nonce = 0; nonce < 10_000L; nonce++) {
            BigDecimal roll = service.deriveDiceRoll(serverSeed, clientSeed, nonce);
            assertEquals(2, roll.scale());
            assertTrue(roll.compareTo(min) >= 0 && roll.compareTo(max) <= 0,
                    "Roll out of bounds at nonce " + nonce + ": " + roll);
            sum += roll.doubleValue();
        }

        double mean = sum / 10_000.0d;
        assertTrue(Math.abs(mean - 50.0d) <= 1.5d,
                "Expected sample mean near 50.0 ± 1.5, got: " + mean);
    }

    @Test
    void deriveUniformIntAcrossMultipleCursorsAlwaysWithinBounds() {
        String serverSeed = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        String clientSeed = "blackjack-deck-seed";

        int maxExclusive = 52;
        for (int drawIndex = 0; drawIndex < 52; drawIndex++) {
            int result = service.deriveUniformInt(serverSeed, clientSeed, 7L, drawIndex, maxExclusive);
            assertTrue(result >= 0 && result < maxExclusive,
                    "Draw out of bounds at drawIndex " + drawIndex + ": " + result);
        }

        // Also verify Roulette bound (37) across cursor boundaries
        for (int drawIndex = 0; drawIndex < 24; drawIndex++) {
            int roulettePocket = service.deriveUniformInt(serverSeed, clientSeed, 99L, drawIndex, 37);
            assertTrue(roulettePocket >= 0 && roulettePocket < 37,
                    "Roulette pocket out of bounds at drawIndex " + drawIndex + ": " + roulettePocket);
        }
    }
}

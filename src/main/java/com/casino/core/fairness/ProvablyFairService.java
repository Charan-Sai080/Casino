package com.casino.core.fairness;

import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * Stateless, game-agnostic provably fair cryptographic core built exclusively
 * on JDK 17 standard library primitives.
 */
@Service
public class ProvablyFairService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final HexFormat HEX_FORMAT = HexFormat.of();

    private static final int SERVER_SEED_BYTE_LENGTH = 32;
    private static final int HMAC_HEX_LENGTH = 64;
    private static final int BYTE_GROUPS_PER_HMAC = 8;
    private static final int BYTES_PER_FLOAT = 4;

    private static final String SHA_256_ALGORITHM = "SHA-256";
    private static final String HMAC_SHA_256_ALGORITHM = "HmacSHA256";

    /**
     * Generates a cryptographically secure 256-bit server seed encoded as
     * a 64-character lowercase hexadecimal string.
     */
    public String generateServerSeed() {
        byte[] bytes = new byte[SERVER_SEED_BYTE_LENGTH];
        SECURE_RANDOM.nextBytes(bytes);
        return HEX_FORMAT.formatHex(bytes);
    }

    /**
     * Computes the SHA-256 commitment digest of a UTF-8 seed as a
     * 64-character lowercase hexadecimal string.
     */
    public String hashSeed(String seed) {
        requireNonBlank(seed, "seed");
        try {
            MessageDigest digest = MessageDigest.getInstance(SHA_256_ALGORITHM);
            byte[] hashed = digest.digest(seed.getBytes(StandardCharsets.UTF_8));
            return HEX_FORMAT.formatHex(hashed);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }

    /**
     * Derives an HMAC-SHA256 hex digest using {@code serverSeed} as the key
     * and {@code clientSeed + ":" + nonce} as the message.
     */
    public String computeHmacHex(String serverSeed, String clientSeed, long nonce) {
        requireNonBlank(serverSeed, "serverSeed");
        requireNonBlank(clientSeed, "clientSeed");
        requireNonNegative(nonce, "nonce");
        return computeHmacHex(serverSeed, clientSeed + ":" + nonce);
    }

    /**
     * Derives a cursor-indexed HMAC-SHA256 hex digest using {@code serverSeed} as the key
     * and {@code clientSeed + ":" + nonce + ":" + cursor} as the message.
     */
    public String computeHmacHex(String serverSeed, String clientSeed, long nonce, int cursor) {
        requireNonBlank(serverSeed, "serverSeed");
        requireNonBlank(clientSeed, "clientSeed");
        requireNonNegative(nonce, "nonce");
        requireNonNegative(cursor, "cursor");
        return computeHmacHex(serverSeed, clientSeed + ":" + nonce + ":" + cursor);
    }

    /**
     * Converts a 4-byte group from a 64-character HMAC-SHA256 hex digest into a
     * uniform floating-point number in {@code [0.0, 1.0)} using base-256 fractional scaling.
     */
    public double deriveUniformFloat(String hmacHex, int byteGroupIndex) {
        if (hmacHex == null || hmacHex.length() != HMAC_HEX_LENGTH) {
            throw new IllegalArgumentException("hmacHex must be a 64-character hexadecimal string");
        }
        if (byteGroupIndex < 0 || byteGroupIndex >= BYTE_GROUPS_PER_HMAC) {
            throw new IllegalArgumentException("byteGroupIndex must be between 0 and 7");
        }

        byte[] hmacBytes = HEX_FORMAT.parseHex(hmacHex);
        int offset = byteGroupIndex * BYTES_PER_FLOAT;

        int b0 = Byte.toUnsignedInt(hmacBytes[offset]);
        int b1 = Byte.toUnsignedInt(hmacBytes[offset + 1]);
        int b2 = Byte.toUnsignedInt(hmacBytes[offset + 2]);
        int b3 = Byte.toUnsignedInt(hmacBytes[offset + 3]);

        double uniform = b0 / 256.0
                + b1 / 65536.0
                + b2 / 16777216.0
                + b3 / 4294967296.0;

        // Guard against any hypothetical IEEE-754 rounding pushing the upper bound to 1.0.
        return uniform >= 1.0 ? Math.nextDown(1.0) : uniform;
    }

    /**
     * Derives a Dice outcome in {@code [0.00, 99.99]} (scale 2) from an HMAC-SHA256 hex digest.
     */
    public BigDecimal deriveDiceRoll(String hmacHex) {
        double uniform = deriveUniformFloat(hmacHex, 0);
        int scaled = (int) Math.floor(uniform * 10000.0);
        int clamped = Math.min(9999, Math.max(0, scaled));
        return BigDecimal.valueOf(clamped, 2);
    }

    /**
     * Derives a Dice outcome in {@code [0.00, 99.99]} (scale 2) directly from seeds and nonce.
     */
    public BigDecimal deriveDiceRoll(String serverSeed, String clientSeed, long nonce) {
        String hmacHex = computeHmacHex(serverSeed, clientSeed, nonce);
        return deriveDiceRoll(hmacHex);
    }

    /**
     * Derives a uniform integer in {@code [0, maxExclusive)} for multi-draw games
     * (e.g. Roulette or Fisher-Yates deck shuffles) by mapping {@code drawIndex}
     * across 8-group HMAC cursors.
     */
    public int deriveUniformInt(String serverSeed, String clientSeed, long nonce, int drawIndex, int maxExclusive) {
        requireNonNegative(drawIndex, "drawIndex");
        if (maxExclusive <= 0) {
            throw new IllegalArgumentException("maxExclusive must be greater than 0");
        }

        int hmacCursor = drawIndex / BYTE_GROUPS_PER_HMAC;
        int byteGroup = drawIndex % BYTE_GROUPS_PER_HMAC;
        String hmacHex = computeHmacHex(serverSeed, clientSeed, nonce, hmacCursor);
        double uniform = deriveUniformFloat(hmacHex, byteGroup);

        long scaled = (long) Math.floor(uniform * (double) maxExclusive);
        return (int) Math.min((long) maxExclusive - 1L, Math.max(0L, scaled));
    }

    private String computeHmacHex(String serverSeed, String message) {
        try {
            Mac mac = Mac.getInstance(HMAC_SHA_256_ALGORITHM);
            SecretKeySpec keySpec = new SecretKeySpec(
                    serverSeed.getBytes(StandardCharsets.UTF_8),
                    HMAC_SHA_256_ALGORITHM
            );
            mac.init(keySpec);
            byte[] digest = mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
            return HEX_FORMAT.formatHex(digest);
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException("Failed to compute HMAC-SHA256", e);
        }
    }

    private static void requireNonBlank(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " must not be null or blank");
        }
    }

    private static void requireNonNegative(long value, String fieldName) {
        if (value < 0) {
            throw new IllegalArgumentException(fieldName + " must not be negative");
        }
    }
}

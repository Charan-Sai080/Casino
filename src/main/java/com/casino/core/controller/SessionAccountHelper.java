package com.casino.core.controller;

import java.util.UUID;

/**
 * Utility methods for extracting and validating account identifiers from HTTP session attributes.
 */
public final class SessionAccountHelper {

    private SessionAccountHelper() {
    }

    /**
     * Parses a session {@code account_id} string into a {@link UUID}, returning {@code null}
     * if the input is null, blank, or not a valid UUID.
     */
    public static UUID parseAccountId(String accountIdStr) {
        if (accountIdStr == null || accountIdStr.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(accountIdStr);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}

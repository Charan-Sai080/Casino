package com.casino.core.exception;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void dataIntegrityViolationReturnsSanitized400Message() {
        DataIntegrityViolationException ex = new DataIntegrityViolationException(
                "could not execute statement; SQL [n/a]; constraint [uk_wallet_tx_idempotency]"
        );

        ResponseEntity<String> response = handler.handleDataIntegrityViolation(ex);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("Request violates data integrity or duplicate constraint", response.getBody());
        assertFalse(response.getBody().contains("uk_wallet_tx_idempotency"));
    }

    @Test
    void illegalArgumentAndInsufficientFundsReturn400WithMessage() {
        ResponseEntity<String> badArg = handler.handleBadRequestExceptions(
                new IllegalArgumentException("Invalid bet target")
        );
        ResponseEntity<String> noFunds = handler.handleBadRequestExceptions(
                new InsufficientFundsException("Insufficient funds")
        );

        assertEquals(HttpStatus.BAD_REQUEST, badArg.getStatusCode());
        assertEquals("Invalid bet target", badArg.getBody());
        assertEquals(HttpStatus.BAD_REQUEST, noFunds.getStatusCode());
        assertEquals("Insufficient funds", noFunds.getBody());
    }

    @Test
    void illegalStateReturns409ConflictWithMessage() {
        ResponseEntity<String> conflict = handler.handleConflictExceptions(
                new IllegalStateException("Finish active Blackjack round before starting a new one")
        );

        assertEquals(HttpStatus.CONFLICT, conflict.getStatusCode());
        assertEquals("Finish active Blackjack round before starting a new one", conflict.getBody());
    }
}

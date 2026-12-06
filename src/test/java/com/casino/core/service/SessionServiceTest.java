package com.casino.core.service;

import com.casino.core.domain.Account;
import com.casino.core.domain.WalletTransaction;
import com.casino.core.repository.AccountRepository;
import com.casino.core.repository.WalletTransactionRepository;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class SessionServiceTest {

    @Test
    void createSessionAccountCreatesAccountAndInitialGrantTransaction() throws Exception {
        List<Account> savedAccounts = new ArrayList<>();
        List<WalletTransaction> savedTransactions = new ArrayList<>();
        UUID generatedAccountId = UUID.randomUUID();

        AccountRepository accountRepository = (AccountRepository) Proxy.newProxyInstance(
                AccountRepository.class.getClassLoader(),
                new Class<?>[]{AccountRepository.class},
                (proxy, method, args) -> {
                    if ("save".equals(method.getName())) {
                        Account account = (Account) args[0];
                        Field idField = Account.class.getDeclaredField("id");
                        idField.setAccessible(true);
                        idField.set(account, generatedAccountId);
                        savedAccounts.add(account);
                        return account;
                    }
                    throw new UnsupportedOperationException("Unexpected AccountRepository call: " + method.getName());
                }
        );

        WalletTransactionRepository txRepository = (WalletTransactionRepository) Proxy.newProxyInstance(
                WalletTransactionRepository.class.getClassLoader(),
                new Class<?>[]{WalletTransactionRepository.class},
                (proxy, method, args) -> {
                    if ("save".equals(method.getName())) {
                        WalletTransaction tx = (WalletTransaction) args[0];
                        savedTransactions.add(tx);
                        return tx;
                    }
                    throw new UnsupportedOperationException("Unexpected WalletTransactionRepository call: " + method.getName());
                }
        );

        SessionService sessionService = new SessionService(accountRepository, txRepository);
        Account account = sessionService.createSessionAccount();

        assertNotNull(account);
        assertEquals(generatedAccountId, account.getId());
        assertEquals(1, savedAccounts.size());
        assertEquals(1, savedTransactions.size());

        WalletTransaction grant = savedTransactions.get(0);
        assertSame(account, readField(grant, "account"));
        assertEquals(0, new BigDecimal("10000.00").compareTo((BigDecimal) readField(grant, "amount")));
        assertEquals("INITIAL_GRANT", readField(grant, "transactionType"));
        assertEquals("initial-grant-" + generatedAccountId, readField(grant, "idempotencyKey"));
    }

    private static Object readField(Object target, String fieldName) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        return field.get(target);
    }
}

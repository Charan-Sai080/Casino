package com.casino.core.service;

import com.casino.core.domain.Account;
import com.casino.core.domain.WalletTransaction;
import com.casino.core.repository.AccountRepository;
import com.casino.core.repository.WalletTransactionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

@Service
public class SessionService {

    private static final BigDecimal INITIAL_GRANT_AMOUNT = new BigDecimal("10000.00");
    private static final String INITIAL_GRANT_TYPE = "INITIAL_GRANT";

    private final AccountRepository accountRepository;
    private final WalletTransactionRepository walletTransactionRepository;

    public SessionService(AccountRepository accountRepository,
                          WalletTransactionRepository walletTransactionRepository) {
        this.accountRepository = accountRepository;
        this.walletTransactionRepository = walletTransactionRepository;
    }

    @Transactional
    public Account createSessionAccount() {
        Account savedAccount = accountRepository.save(new Account());

        WalletTransaction initialGrant = new WalletTransaction();
        initialGrant.setAccount(savedAccount);
        initialGrant.setAmount(INITIAL_GRANT_AMOUNT);
        initialGrant.setTransactionType(INITIAL_GRANT_TYPE);
        initialGrant.setIdempotencyKey("initial-grant-" + savedAccount.getId());
        walletTransactionRepository.save(initialGrant);

        return savedAccount;
    }
}

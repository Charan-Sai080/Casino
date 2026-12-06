package com.casino.core.fairness;

import com.casino.core.domain.Account;
import com.casino.core.fairness.dto.SeedResponse;
import com.casino.core.fairness.dto.SeedRotationResponse;
import com.casino.core.repository.AccountRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/**
 * Manages the provably fair commit-reveal seed lifecycle and atomic nonce consumption across all games.
 * Enforces strict lock ordering: {@code Account} first, then {@code GameSeed}.
 */
@Service
public class SeedService {

    private static final int DEFAULT_CLIENT_SEED_LENGTH = 16;
    private static final int MAX_CLIENT_SEED_LENGTH = 64;

    private final GameSeedRepository gameSeedRepository;
    private final AccountRepository accountRepository;
    private final ProvablyFairService provablyFairService;

    public SeedService(GameSeedRepository gameSeedRepository,
                       AccountRepository accountRepository,
                       ProvablyFairService provablyFairService) {
        this.gameSeedRepository = gameSeedRepository;
        this.accountRepository = accountRepository;
        this.provablyFairService = provablyFairService;
    }

    @Transactional
    public SeedResponse getOrCreateActiveSeed(UUID accountId) {
        validateAccountId(accountId);
        Account account = lockAccount(accountId);
        GameSeed activeSeed = gameSeedRepository.findActiveByAccountIdForUpdate(accountId)
                .orElseGet(() -> createAndSaveActiveSeed(account, null));
        return SeedResponse.from(activeSeed);
    }

    @Transactional
    public SeedConsumption consumeNextNonce(UUID accountId) {
        validateAccountId(accountId);
        Account account = lockAccount(accountId);
        GameSeed activeSeed = gameSeedRepository.findActiveByAccountIdForUpdate(accountId)
                .orElseGet(() -> createAndSaveActiveSeed(account, null));

        long usedNonce = activeSeed.getNonce();
        activeSeed.setNonce(usedNonce + 1L);
        GameSeed saved = gameSeedRepository.save(activeSeed);

        return new SeedConsumption(
                saved.getId(),
                saved.getServerSeed(),
                saved.getServerSeedHash(),
                saved.getClientSeed(),
                usedNonce
        );
    }

    @Transactional
    public SeedRotationResponse rotateSeed(UUID accountId, String nextClientSeed) {
        validateAccountId(accountId);
        if (nextClientSeed != null && !nextClientSeed.isBlank()) {
            validateClientSeed(nextClientSeed);
        }

        Account account = lockAccount(accountId);
        GameSeed currentSeed = gameSeedRepository.findActiveByAccountIdForUpdate(accountId)
                .orElseGet(() -> createAndSaveActiveSeed(account, null));

        currentSeed.setStatus(SeedStatus.REVEALED);
        currentSeed.setRevealedAt(Instant.now());
        GameSeed revealedSeed = gameSeedRepository.saveAndFlush(currentSeed);

        String resolvedClientSeed = (nextClientSeed == null || nextClientSeed.isBlank())
                ? revealedSeed.getClientSeed()
                : nextClientSeed;
        GameSeed newActiveSeed = createAndSaveActiveSeed(account, resolvedClientSeed);

        return new SeedRotationResponse(
                SeedResponse.from(revealedSeed),
                SeedResponse.from(newActiveSeed)
        );
    }

    @Transactional
    public SeedResponse updateClientSeed(UUID accountId, String newClientSeed) {
        validateAccountId(accountId);
        validateClientSeed(newClientSeed);

        Account account = lockAccount(accountId);
        GameSeed saved = gameSeedRepository.findActiveByAccountIdForUpdate(accountId)
                .map(activeSeed -> {
                    activeSeed.setClientSeed(newClientSeed);
                    return gameSeedRepository.save(activeSeed);
                })
                .orElseGet(() -> createAndSaveActiveSeed(account, newClientSeed));
        return SeedResponse.from(saved);
    }

    private Account lockAccount(UUID accountId) {
        validateAccountId(accountId);
        return accountRepository.findByIdForUpdate(accountId)
                .orElseThrow(() -> new IllegalArgumentException("Account not found: " + accountId));
    }

    private static void validateAccountId(UUID accountId) {
        if (accountId == null) {
            throw new IllegalArgumentException("accountId must not be null");
        }
    }

    private GameSeed createAndSaveActiveSeed(Account account, String clientSeed) {
        String serverSeed = provablyFairService.generateServerSeed();
        String serverSeedHash = provablyFairService.hashSeed(serverSeed);
        String resolvedClientSeed = (clientSeed == null || clientSeed.isBlank())
                ? provablyFairService.generateServerSeed().substring(0, DEFAULT_CLIENT_SEED_LENGTH)
                : clientSeed;

        GameSeed seed = new GameSeed();
        seed.setAccount(account);
        seed.setServerSeed(serverSeed);
        seed.setServerSeedHash(serverSeedHash);
        seed.setClientSeed(resolvedClientSeed);
        seed.setNonce(0L);
        seed.setStatus(SeedStatus.ACTIVE);
        return gameSeedRepository.save(seed);
    }

    private static void validateClientSeed(String clientSeed) {
        if (clientSeed == null || clientSeed.isBlank() || clientSeed.length() > MAX_CLIENT_SEED_LENGTH) {
            throw new IllegalArgumentException(
                    "clientSeed must be non-blank and at most " + MAX_CLIENT_SEED_LENGTH + " characters"
            );
        }
    }
}

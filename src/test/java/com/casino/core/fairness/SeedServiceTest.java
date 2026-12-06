package com.casino.core.fairness;

import com.casino.core.domain.Account;
import com.casino.core.fairness.dto.SeedResponse;
import com.casino.core.fairness.dto.SeedRotationResponse;
import com.casino.core.repository.AccountRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SeedServiceTest {

    private ProvablyFairService provablyFairService;
    private UUID accountId;
    private Account account;
    private Map<UUID, Account> accounts;
    private Map<UUID, GameSeed> seeds;
    private List<String> lockAcquisitionOrder;
    private List<String> repoSaveEvents;
    private SeedService seedService;

    @BeforeEach
    void setUp() throws Exception {
        provablyFairService = new ProvablyFairService();
        accountId = UUID.randomUUID();
        account = new Account();
        setField(account, "id", accountId);

        accounts = new ConcurrentHashMap<>();
        accounts.put(accountId, account);
        seeds = new ConcurrentHashMap<>();
        lockAcquisitionOrder = new ArrayList<>();
        repoSaveEvents = new ArrayList<>();

        AccountRepository accountRepository = (AccountRepository) Proxy.newProxyInstance(
                AccountRepository.class.getClassLoader(),
                new Class<?>[]{AccountRepository.class},
                (proxy, method, args) -> {
                    if ("findByIdForUpdate".equals(method.getName())) {
                        lockAcquisitionOrder.add("ACCOUNT");
                        return Optional.ofNullable(accounts.get(args[0]));
                    }
                    throw new UnsupportedOperationException("Unexpected AccountRepository call: " + method.getName());
                }
        );

        GameSeedRepository gameSeedRepository = (GameSeedRepository) Proxy.newProxyInstance(
                GameSeedRepository.class.getClassLoader(),
                new Class<?>[]{GameSeedRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "findActiveByAccountIdForUpdate" -> {
                        lockAcquisitionOrder.add("GAME_SEED");
                        UUID targetAccountId = (UUID) args[0];
                        yield seeds.values().stream()
                                .filter(s -> s.getAccount().getId().equals(targetAccountId)
                                        && s.getStatus() == SeedStatus.ACTIVE)
                                .findFirst();
                    }
                    case "findByAccountIdAndStatus" -> {
                        UUID targetAccountId = (UUID) args[0];
                        SeedStatus status = (SeedStatus) args[1];
                        yield seeds.values().stream()
                                .filter(s -> s.getAccount().getId().equals(targetAccountId)
                                        && s.getStatus() == status)
                                .findFirst();
                    }
                    case "save", "saveAndFlush" -> {
                        GameSeed seed = (GameSeed) args[0];
                        if (seed.getId() == null) {
                            seed.setId(UUID.randomUUID());
                        }
                        if (seed.getCreatedAt() == null) {
                            seed.setCreatedAt(Instant.now());
                        }
                        seeds.put(seed.getId(), seed);
                        repoSaveEvents.add(method.getName() + ":" + seed.getStatus());
                        yield seed;
                    }
                    default -> throw new UnsupportedOperationException("Unexpected GameSeedRepository call: " + method.getName());
                }
        );

        seedService = new SeedService(gameSeedRepository, accountRepository, provablyFairService);
    }

    @Test
    void getOrCreateActiveSeedNeverExposesServerSeedAndLocksAccountFirst() {
        SeedResponse response = seedService.getOrCreateActiveSeed(accountId);

        assertNotNull(response.seedId());
        assertNull(response.serverSeed(), "Active seed response must never expose serverSeed");
        assertEquals(SeedStatus.ACTIVE, response.status());
        assertEquals(0L, response.nonce());
        assertNull(response.revealedAt());
        assertNotNull(response.clientSeed());
        assertTrue(!response.clientSeed().isBlank());

        GameSeed stored = seeds.get(response.seedId());
        assertNotNull(stored);
        assertEquals(64, stored.getServerSeed().length());
        assertEquals(provablyFairService.hashSeed(stored.getServerSeed()), response.serverSeedHash());
        assertEquals(List.of("ACCOUNT", "GAME_SEED"), lockAcquisitionOrder);

        SeedResponse secondCall = seedService.getOrCreateActiveSeed(accountId);
        assertEquals(response.seedId(), secondCall.seedId());
        assertEquals(1, seeds.size());
    }

    @Test
    void consumeNextNonceIncrementsSequentiallyAndReturnsAccurateSnapshot() {
        SeedConsumption first = seedService.consumeNextNonce(accountId);
        SeedConsumption second = seedService.consumeNextNonce(accountId);
        SeedConsumption third = seedService.consumeNextNonce(accountId);

        assertEquals(0L, first.nonce());
        assertEquals(1L, second.nonce());
        assertEquals(2L, third.nonce());

        assertEquals(first.seedId(), second.seedId());
        assertEquals(second.seedId(), third.seedId());
        assertEquals(first.serverSeed(), second.serverSeed());
        assertEquals(provablyFairService.hashSeed(first.serverSeed()), first.serverSeedHash());
        assertEquals(first.clientSeed(), second.clientSeed());

        GameSeed stored = seeds.get(first.seedId());
        assertEquals(3L, stored.getNonce());
    }

    @Test
    void rotateSeedRevealsOldSeedAndCreatesFreshActiveSeedAtNonceZero() {
        SeedConsumption c0 = seedService.consumeNextNonce(accountId);
        seedService.consumeNextNonce(accountId);
        repoSaveEvents.clear();

        SeedRotationResponse rotation = seedService.rotateSeed(accountId, "next-player-seed");

        assertEquals(List.of("saveAndFlush:REVEALED", "save:ACTIVE"), repoSaveEvents);

        SeedResponse revealed = rotation.revealedSeed();
        SeedResponse active = rotation.activeSeed();

        assertEquals(c0.seedId(), revealed.seedId());
        assertEquals(SeedStatus.REVEALED, revealed.status());
        assertNotNull(revealed.revealedAt());
        assertEquals(c0.serverSeed(), revealed.serverSeed());
        assertEquals(provablyFairService.hashSeed(revealed.serverSeed()), revealed.serverSeedHash());
        assertEquals(2L, revealed.nonce());

        assertNotEquals(revealed.seedId(), active.seedId());
        assertEquals(SeedStatus.ACTIVE, active.status());
        assertNull(active.serverSeed(), "New active seed must mask serverSeed");
        assertEquals(0L, active.nonce());
        assertEquals("next-player-seed", active.clientSeed());
        assertNull(active.revealedAt());
    }

    @Test
    void rotateSeedCarriesOverClientSeedWhenNextClientSeedIsBlankOrNull() {
        SeedResponse initial = seedService.updateClientSeed(accountId, "carried-seed");

        SeedRotationResponse rotation = seedService.rotateSeed(accountId, "   ");

        assertEquals("carried-seed", rotation.revealedSeed().clientSeed());
        assertEquals("carried-seed", rotation.activeSeed().clientSeed());
        assertNotEquals(initial.seedId(), rotation.activeSeed().seedId());
    }

    @Test
    void updateClientSeedUpdatesActiveSeedOnceAndRejectsInvalidSeeds() {
        repoSaveEvents.clear();
        SeedResponse updated = seedService.updateClientSeed(accountId, "my-lucky-seed-2026");
        assertEquals("my-lucky-seed-2026", updated.clientSeed());
        assertNull(updated.serverSeed());
        assertEquals(List.of("save:ACTIVE"), repoSaveEvents);

        repoSaveEvents.clear();
        String maxLenSeed = "a".repeat(64);
        SeedResponse maxUpdated = seedService.updateClientSeed(accountId, maxLenSeed);
        assertEquals(maxLenSeed, maxUpdated.clientSeed());
        assertEquals(List.of("save:ACTIVE"), repoSaveEvents);

        assertThrows(IllegalArgumentException.class, () -> seedService.updateClientSeed(accountId, null));
        assertThrows(IllegalArgumentException.class, () -> seedService.updateClientSeed(accountId, ""));
        assertThrows(IllegalArgumentException.class, () -> seedService.updateClientSeed(accountId, "   "));
        assertThrows(IllegalArgumentException.class, () -> seedService.updateClientSeed(accountId, "a".repeat(65)));
    }

    @Test
    void rejectsNullAccountIdUpfrontAcrossAllMethods() {
        assertThrows(IllegalArgumentException.class, () -> seedService.getOrCreateActiveSeed(null));
        assertThrows(IllegalArgumentException.class, () -> seedService.consumeNextNonce(null));
        assertThrows(IllegalArgumentException.class, () -> seedService.rotateSeed(null, "next-seed"));
        assertThrows(IllegalArgumentException.class, () -> seedService.updateClientSeed(null, "new-seed"));
        assertTrue(lockAcquisitionOrder.isEmpty());
        assertTrue(repoSaveEvents.isEmpty());
    }

    private static void setField(Object target, String fieldName, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }
}

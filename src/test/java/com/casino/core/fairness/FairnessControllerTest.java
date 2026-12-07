package com.casino.core.fairness;

import com.casino.core.exception.GlobalExceptionHandler;
import com.casino.core.fairness.dto.SeedResponse;
import com.casino.core.fairness.dto.SeedRotationResponse;
import com.casino.core.game.card.ProvablyFairDeckService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class FairnessControllerTest {

    private MockMvc mockMvc;
    private StubSeedService seedService;
    private ProvablyFairService provablyFairService;
    private ProvablyFairDeckService provablyFairDeckService;

    @BeforeEach
    void setUp() {
        seedService = new StubSeedService();
        provablyFairService = new ProvablyFairService();
        provablyFairDeckService = new ProvablyFairDeckService(provablyFairService);

        ObjectMapper objectMapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        FairnessController controller = new FairnessController(
                seedService,
                provablyFairService,
                provablyFairDeckService
        );
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper))
                .build();
    }

    @Test
    void getActiveSeedReturns401WithoutSessionOrInvalidUuid() throws Exception {
        mockMvc.perform(get("/api/fairness/seeds/active"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/fairness/seeds/active")
                        .sessionAttr("account_id", "   "))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/fairness/seeds/active")
                        .sessionAttr("account_id", "not-a-valid-uuid"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void getActiveSeedReturnsMaskedActiveSeed() throws Exception {
        UUID accountId = UUID.randomUUID();
        UUID seedId = UUID.randomUUID();
        seedService.nextActiveSeed = new SeedResponse(
                seedId,
                null,
                "a".repeat(64),
                "client-seed-1",
                5L,
                SeedStatus.ACTIVE,
                Instant.parse("2026-12-06T16:00:00Z"),
                null
        );

        mockMvc.perform(get("/api/fairness/seeds/active")
                        .sessionAttr("account_id", accountId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.seedId").value(seedId.toString()))
                .andExpect(jsonPath("$.serverSeed").value(nullValue()))
                .andExpect(jsonPath("$.serverSeedHash").value("a".repeat(64)))
                .andExpect(jsonPath("$.clientSeed").value("client-seed-1"))
                .andExpect(jsonPath("$.nonce").value(5))
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        assertEquals(accountId, seedService.lastAccountId);
    }

    @Test
    void rotateSeedReturns401WithoutSession() throws Exception {
        mockMvc.perform(post("/api/fairness/seeds/rotate"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/fairness/seeds/rotate")
                        .sessionAttr("account_id", "bad-uuid"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rotateSeedRevealsOldSeedAndReturnsMaskedNewSeed() throws Exception {
        UUID accountId = UUID.randomUUID();
        UUID oldSeedId = UUID.randomUUID();
        UUID newSeedId = UUID.randomUUID();

        seedService.nextRotationResponse = new SeedRotationResponse(
                new SeedResponse(
                        oldSeedId,
                        "revealed-server-seed",
                        "old-hash",
                        "old-client",
                        12L,
                        SeedStatus.REVEALED,
                        Instant.parse("2026-12-06T15:00:00Z"),
                        Instant.parse("2026-12-06T16:00:00Z")
                ),
                new SeedResponse(
                        newSeedId,
                        null,
                        "new-hash",
                        "next-lucky-seed",
                        0L,
                        SeedStatus.ACTIVE,
                        Instant.parse("2026-12-06T16:00:00Z"),
                        null
                )
        );

        mockMvc.perform(post("/api/fairness/seeds/rotate")
                        .sessionAttr("account_id", accountId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nextClientSeed\":\"next-lucky-seed\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revealedSeed.seedId").value(oldSeedId.toString()))
                .andExpect(jsonPath("$.revealedSeed.serverSeed").value("revealed-server-seed"))
                .andExpect(jsonPath("$.revealedSeed.status").value("REVEALED"))
                .andExpect(jsonPath("$.activeSeed.seedId").value(newSeedId.toString()))
                .andExpect(jsonPath("$.activeSeed.serverSeed").value(nullValue()))
                .andExpect(jsonPath("$.activeSeed.clientSeed").value("next-lucky-seed"))
                .andExpect(jsonPath("$.activeSeed.status").value("ACTIVE"));

        assertEquals(accountId, seedService.lastAccountId);
        assertEquals("next-lucky-seed", seedService.lastNextClientSeed);
    }

    @Test
    void rotateSeedAllowsEmptyRequestBodyAndRejectsTooLongClientSeed() throws Exception {
        UUID accountId = UUID.randomUUID();
        seedService.nextRotationResponse = new SeedRotationResponse(
                new SeedResponse(UUID.randomUUID(), "old", "h1", "c1", 1L, SeedStatus.REVEALED, Instant.now(), Instant.now()),
                new SeedResponse(UUID.randomUUID(), null, "h2", "c1", 0L, SeedStatus.ACTIVE, Instant.now(), null)
        );

        mockMvc.perform(post("/api/fairness/seeds/rotate")
                        .sessionAttr("account_id", accountId.toString()))
                .andExpect(status().isOk());
        assertNull(seedService.lastNextClientSeed);

        String tooLong = "x".repeat(65);
        mockMvc.perform(post("/api/fairness/seeds/rotate")
                        .sessionAttr("account_id", accountId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nextClientSeed\":\"" + tooLong + "\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void updateClientSeedValidatesSessionAndPayload() throws Exception {
        UUID accountId = UUID.randomUUID();
        UUID seedId = UUID.randomUUID();
        seedService.nextUpdatedSeed = new SeedResponse(
                seedId,
                null,
                "hash-1",
                "my-lucky-seed-2026",
                3L,
                SeedStatus.ACTIVE,
                Instant.now(),
                null
        );

        mockMvc.perform(put("/api/fairness/seeds/client")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"clientSeed\":\"my-lucky-seed-2026\"}"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(put("/api/fairness/seeds/client")
                        .sessionAttr("account_id", accountId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"clientSeed\":\"my-lucky-seed-2026\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.seedId").value(seedId.toString()))
                .andExpect(jsonPath("$.serverSeed").value(nullValue()))
                .andExpect(jsonPath("$.clientSeed").value("my-lucky-seed-2026"));

        assertEquals("my-lucky-seed-2026", seedService.lastUpdatedClientSeed);

        mockMvc.perform(put("/api/fairness/seeds/client")
                        .sessionAttr("account_id", accountId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"clientSeed\":\"   \"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(put("/api/fairness/seeds/client")
                        .sessionAttr("account_id", accountId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"clientSeed\":\"" + "z".repeat(65) + "\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void verifyIsPublicAndMatchesProvablyFairServiceDeterministically() throws Exception {
        String serverSeed = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        String clientSeed = "player-seed-2026";
        long nonce = 7L;

        String expectedHash = provablyFairService.hashSeed(serverSeed);
        String expectedHmac = provablyFairService.computeHmacHex(serverSeed, clientSeed, nonce);
        BigDecimal expectedRoll = provablyFairService.deriveDiceRoll(expectedHmac);

        mockMvc.perform(get("/api/fairness/verify")
                        .param("serverSeed", serverSeed)
                        .param("clientSeed", clientSeed)
                        .param("nonce", String.valueOf(nonce)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.gameType").value("DICE"))
                .andExpect(jsonPath("$.serverSeedHash").value(expectedHash))
                .andExpect(jsonPath("$.hmacHex").value(expectedHmac))
                .andExpect(jsonPath("$.rollResult").value(expectedRoll.doubleValue()))
                .andExpect(jsonPath("$.deck").doesNotExist());
    }

    @Test
    void verifyBlackjackReturnsDeterministic52CardDeckAndOmitsRollResult() throws Exception {
        String serverSeed = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        String clientSeed = "bj-player-seed-2026";
        long nonce = 3L;

        String expectedHash = provablyFairService.hashSeed(serverSeed);
        String expectedHmac = provablyFairService.computeHmacHex(serverSeed, clientSeed, nonce);
        List<String> expectedDeck = provablyFairDeckService.shuffleDeckCodes(serverSeed, clientSeed, nonce);

        String firstResponse = mockMvc.perform(get("/api/fairness/verify")
                        .param("gameType", "BLACKJACK")
                        .param("serverSeed", serverSeed)
                        .param("clientSeed", clientSeed)
                        .param("nonce", String.valueOf(nonce)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.gameType").value("BLACKJACK"))
                .andExpect(jsonPath("$.serverSeedHash").value(expectedHash))
                .andExpect(jsonPath("$.hmacHex").value(expectedHmac))
                .andExpect(jsonPath("$.rollResult").doesNotExist())
                .andExpect(jsonPath("$.deck", hasSize(52)))
                .andExpect(jsonPath("$.deck[0]").value(expectedDeck.get(0)))
                .andExpect(jsonPath("$.deck[51]").value(expectedDeck.get(51)))
                .andReturn()
                .getResponse()
                .getContentAsString();

        String secondResponse = mockMvc.perform(get("/api/fairness/verify")
                        .param("gameType", "BLACKJACK")
                        .param("serverSeed", serverSeed)
                        .param("clientSeed", clientSeed)
                        .param("nonce", String.valueOf(nonce)))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertEquals(firstResponse, secondResponse);
    }

    @Test
    void verifyRejectsInvalidNonceOrUnsupportedGameType() throws Exception {
        String serverSeed = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

        mockMvc.perform(get("/api/fairness/verify")
                        .param("serverSeed", serverSeed)
                        .param("clientSeed", "player-seed")
                        .param("nonce", "-1"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/fairness/verify")
                        .param("gameType", "ROULETTE")
                        .param("serverSeed", serverSeed)
                        .param("clientSeed", "player-seed")
                        .param("nonce", "0"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/fairness/verify")
                        .param("gameType", "UNKNOWN_GAME")
                        .param("serverSeed", serverSeed)
                        .param("clientSeed", "player-seed")
                        .param("nonce", "0"))
                .andExpect(status().isBadRequest());
    }

    private static class StubSeedService extends SeedService {
        private SeedResponse nextActiveSeed;
        private SeedRotationResponse nextRotationResponse;
        private SeedResponse nextUpdatedSeed;
        private UUID lastAccountId;
        private String lastNextClientSeed;
        private String lastUpdatedClientSeed;

        StubSeedService() {
            super(null, null, null);
        }

        @Override
        public SeedResponse getOrCreateActiveSeed(UUID accountId) {
            this.lastAccountId = accountId;
            return nextActiveSeed;
        }

        @Override
        public SeedRotationResponse rotateSeed(UUID accountId, String nextClientSeed) {
            this.lastAccountId = accountId;
            this.lastNextClientSeed = nextClientSeed;
            return nextRotationResponse;
        }

        @Override
        public SeedResponse updateClientSeed(UUID accountId, String newClientSeed) {
            this.lastAccountId = accountId;
            this.lastUpdatedClientSeed = newClientSeed;
            return nextUpdatedSeed;
        }
    }
}

package com.casino.core.ws;

import com.casino.core.domain.Account;
import com.casino.core.domain.WalletTransaction;
import com.casino.core.event.OutboxEventRepository;
import com.casino.core.event.worker.AuditLogRepository;
import com.casino.core.event.worker.DeadLetterEventRepository;
import com.casino.core.event.worker.PlayerStatsRepository;
import com.casino.core.event.worker.ProcessedEventRepository;
import com.casino.core.fairness.GameSeed;
import com.casino.core.fairness.GameSeedRepository;
import com.casino.core.fairness.ProvablyFairService;
import com.casino.core.fairness.SeedStatus;
import com.casino.core.game.blackjack.BlackjackHandEvaluator;
import com.casino.core.game.blackjack.BlackjackRound;
import com.casino.core.game.blackjack.BlackjackRoundRepository;
import com.casino.core.game.blackjack.BlackjackState;
import com.casino.core.game.blackjack.dto.BlackjackRoundView;
import com.casino.core.game.card.Card;
import com.casino.core.game.card.ProvablyFairDeckService;
import com.casino.core.game.dice.DiceBetRepository;
import com.casino.core.repository.AccountRepository;
import com.casino.core.repository.WalletTransactionRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpHeaders;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.support.DirtiesContextBeforeModesTestExecutionListener;
import org.springframework.test.context.support.DirtiesContextTestExecutionListener;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.autoconfigure.exclude=" +
                        "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration," +
                        "org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration," +
                        "org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration," +
                        "org.springframework.boot.autoconfigure.data.jpa.JpaRepositoriesAutoConfiguration," +
                        "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration," +
                        "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration," +
                        "org.springframework.boot.autoconfigure.session.SessionAutoConfiguration," +
                        "org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration",
                "spring.cache.type=simple",
                "casino.events.outbox.scheduler-enabled=false",
                "casino.events.rabbitmq.enabled=false"
        }
)
@Import(WebSocketStompIntegrationTest.InMemoryTestConfig.class)
@TestExecutionListeners(
        listeners = {
                DependencyInjectionTestExecutionListener.class,
                DirtiesContextBeforeModesTestExecutionListener.class,
                DirtiesContextTestExecutionListener.class
        },
        mergeMode = TestExecutionListeners.MergeMode.REPLACE_DEFAULTS
)
class WebSocketStompIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private GameSeedRepository gameSeedRepository;

    @Autowired
    private ProvablyFairService provablyFairService;

    @Autowired
    private ProvablyFairDeckService provablyFairDeckService;

    @Test
    void rejectsUnauthenticatedWebSocketUpgradeWith401() {
        HttpClient httpClient = HttpClient.newHttpClient();
        var wsFuture = httpClient.newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + "/ws/casino"), new WebSocket.Listener() {});

        CompletionException ex = assertThrows(CompletionException.class, wsFuture::join);
        WebSocketHandshakeException handshakeEx = assertInstanceOf(WebSocketHandshakeException.class, ex.getCause());
        assertEquals(401, handshakeEx.getResponse().statusCode());
    }

    @Test
    void authenticatedStompSessionStartsBlackjackAndRoutesValidationErrors() throws Exception {
        HttpClient httpClient = HttpClient.newHttpClient();
        HttpRequest sessionRequest = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/sessions"))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();

        HttpResponse<String> sessionResponse = httpClient.send(sessionRequest, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, sessionResponse.statusCode());

        String setCookie = sessionResponse.headers().firstValue("Set-Cookie").orElseThrow();
        String sessionCookie = setCookie.split(";", 2)[0];
        UUID accountId = UUID.fromString(objectMapper.readTree(sessionResponse.body()).get("account_id").asText());

        // Seed a deterministic non-natural-blackjack seed so the round stays in PLAYER_TURN with hidden hole card.
        seedDeterministicNonNaturalRoundSeed(accountId);

        WebSocketStompClient stompClient = new WebSocketStompClient(new StandardWebSocketClient());
        MappingJackson2MessageConverter converter = new MappingJackson2MessageConverter();
        converter.setObjectMapper(objectMapper);
        stompClient.setMessageConverter(converter);

        WebSocketHttpHeaders handshakeHeaders = new WebSocketHttpHeaders();
        handshakeHeaders.add(HttpHeaders.COOKIE, sessionCookie);

        AtomicReference<Throwable> sessionError = new AtomicReference<>();
        BlockingQueue<BlackjackRoundView> blackjackQueue = new LinkedBlockingQueue<>();
        BlockingQueue<Map<?, ?>> errorQueue = new LinkedBlockingQueue<>();

        StompSession stompSession = null;
        try {
            stompSession = stompClient.connectAsync(
                    "ws://localhost:" + port + "/ws/casino",
                    handshakeHeaders,
                    new StompSessionHandlerAdapter() {
                        @Override
                        public void handleException(StompSession session, StompCommand command,
                                                    StompHeaders headers, byte[] payload, Throwable exception) {
                            sessionError.compareAndSet(null, exception);
                        }

                        @Override
                        public void handleTransportError(StompSession session, Throwable exception) {
                            sessionError.compareAndSet(null, exception);
                        }
                    }
            ).get(5, TimeUnit.SECONDS);

            stompSession.subscribe("/user/queue/blackjack", new StompFrameHandler() {
                @Override
                public Type getPayloadType(StompHeaders headers) {
                    return BlackjackRoundView.class;
                }

                @Override
                public void handleFrame(StompHeaders headers, Object payload) {
                    blackjackQueue.add((BlackjackRoundView) payload);
                }
            });

            stompSession.subscribe("/user/queue/errors", new StompFrameHandler() {
                @Override
                public Type getPayloadType(StompHeaders headers) {
                    return Map.class;
                }

                @Override
                public void handleFrame(StompHeaders headers, Object payload) {
                    errorQueue.add((Map<?, ?>) payload);
                }
            });

            // Wait briefly so async SUBSCRIBE frames register on the broker before sending.
            Thread.sleep(150);

            stompSession.send("/app/games/blackjack/start", Map.of("betAmount", new BigDecimal("25.00")));

            BlackjackRoundView view = blackjackQueue.poll(5, TimeUnit.SECONDS);
            assertNotNull(view, "Expected BlackjackRoundView over /user/queue/blackjack");
            assertEquals(BlackjackState.PLAYER_TURN, view.state());
            assertEquals(0, new BigDecimal("25.0000").compareTo(view.initialBet()));
            assertEquals(0, new BigDecimal("9975.0000").compareTo(view.newBalance()));
            assertEquals(2, view.playerCards().size());
            assertEquals(2, view.dealerCards().size());
            assertFalse(view.dealerCards().get(0).hidden());
            assertTrue(view.dealerCards().get(1).hidden());
            assertEquals("??", view.dealerCards().get(1).code());
            assertNull(view.dealerCards().get(1).rank());
            assertNull(view.dealerCards().get(1).suit());

            stompSession.send("/app/games/blackjack/start", Map.of("betAmount", -5));

            Map<?, ?> errorPayload = errorQueue.poll(5, TimeUnit.SECONDS);
            assertNotNull(errorPayload, "Expected sanitized error over /user/queue/errors");
            assertEquals("Invalid Blackjack request payload", errorPayload.get("error"));
            assertNull(sessionError.get(), "Unexpected STOMP session error: " + sessionError.get());
        } finally {
            if (stompSession != null && stompSession.isConnected()) {
                stompSession.disconnect();
            }
            stompClient.stop();
        }
    }

    private void seedDeterministicNonNaturalRoundSeed(UUID accountId) {
        String serverSeed = "a".repeat(64);
        String clientSeed = null;
        for (int attempt = 0; attempt < 100; attempt++) {
            String candidate = "ws-stomp-seed-" + attempt;
            List<Card> deck = provablyFairDeckService.shuffleDeck(serverSeed, candidate, 0L);
            boolean playerNatural = BlackjackHandEvaluator.isBlackjack(List.of(deck.get(0), deck.get(2)));
            boolean dealerNatural = BlackjackHandEvaluator.isBlackjack(List.of(deck.get(1), deck.get(3)));
            if (!playerNatural && !dealerNatural) {
                clientSeed = candidate;
                break;
            }
        }
        assertNotNull(clientSeed, "Could not find non-natural Blackjack seed");

        GameSeed seed = new GameSeed();
        seed.setAccount(accountRepository.getReferenceById(accountId));
        seed.setServerSeed(serverSeed);
        seed.setServerSeedHash(provablyFairService.hashSeed(serverSeed));
        seed.setClientSeed(clientSeed);
        seed.setNonce(0L);
        seed.setStatus(SeedStatus.ACTIVE);
        gameSeedRepository.save(seed);
    }

    @TestConfiguration
    static class InMemoryTestConfig {

        private final Map<UUID, Account> accounts = new ConcurrentHashMap<>();
        private final List<WalletTransaction> transactions = new CopyOnWriteArrayList<>();
        private final Map<UUID, GameSeed> seeds = new ConcurrentHashMap<>();
        private final Map<UUID, BlackjackRound> rounds = new ConcurrentHashMap<>();

        @Bean
        PlatformTransactionManager transactionManager() {
            return new AbstractPlatformTransactionManager() {
                @Override
                protected Object doGetTransaction() {
                    return new Object();
                }

                @Override
                protected void doBegin(Object transaction, TransactionDefinition definition) {
                }

                @Override
                protected void doCommit(DefaultTransactionStatus status) {
                }

                @Override
                protected void doRollback(DefaultTransactionStatus status) {
                }
            };
        }

        @Bean
        AccountRepository accountRepository() {
            return (AccountRepository) Proxy.newProxyInstance(
                    AccountRepository.class.getClassLoader(),
                    new Class<?>[]{AccountRepository.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "save" -> {
                            Account account = (Account) args[0];
                            if (account.getId() == null) {
                                setField(account, "id", UUID.randomUUID());
                            }
                            setField(account, "createdAt", Instant.now());
                            accounts.put(account.getId(), account);
                            yield account;
                        }
                        case "findById", "findByIdForUpdate" ->
                                Optional.ofNullable(accounts.get((UUID) args[0]));
                        case "getReferenceById" -> accounts.get((UUID) args[0]);
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        case "toString" -> "InMemoryAccountRepository";
                        default -> null;
                    }
            );
        }

        @Bean
        WalletTransactionRepository walletTransactionRepository() {
            return (WalletTransactionRepository) Proxy.newProxyInstance(
                    WalletTransactionRepository.class.getClassLoader(),
                    new Class<?>[]{WalletTransactionRepository.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "save" -> {
                            WalletTransaction tx = (WalletTransaction) args[0];
                            if (tx.getId() == null) {
                                tx.setId(UUID.randomUUID());
                            }
                            if (tx.getCreatedAt() == null) {
                                tx.setCreatedAt(Instant.now());
                            }
                            transactions.add(tx);
                            yield tx;
                        }
                        case "getBalanceForAccount" -> {
                            UUID accountId = (UUID) args[0];
                            yield transactions.stream()
                                    .filter(tx -> tx.getAccount() != null && accountId.equals(tx.getAccount().getId()))
                                    .map(WalletTransaction::getAmount)
                                    .reduce(BigDecimal.ZERO, BigDecimal::add)
                                    .setScale(4, RoundingMode.HALF_EVEN);
                        }
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        case "toString" -> "InMemoryWalletTransactionRepository";
                        default -> null;
                    }
            );
        }

        @Bean
        GameSeedRepository gameSeedRepository() {
            return (GameSeedRepository) Proxy.newProxyInstance(
                    GameSeedRepository.class.getClassLoader(),
                    new Class<?>[]{GameSeedRepository.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "save", "saveAndFlush" -> {
                            GameSeed seed = (GameSeed) args[0];
                            if (seed.getId() == null) {
                                seed.setId(UUID.randomUUID());
                            }
                            if (seed.getCreatedAt() == null) {
                                seed.setCreatedAt(Instant.now());
                            }
                            seeds.put(seed.getId(), seed);
                            yield seed;
                        }
                        case "findActiveByAccountIdForUpdate" -> {
                            UUID accountId = (UUID) args[0];
                            yield seeds.values().stream()
                                    .filter(s -> s.getAccount() != null
                                            && accountId.equals(s.getAccount().getId())
                                            && s.getStatus() == SeedStatus.ACTIVE)
                                    .findFirst();
                        }
                        case "findByAccountIdAndStatus" -> {
                            UUID accountId = (UUID) args[0];
                            SeedStatus status = (SeedStatus) args[1];
                            yield seeds.values().stream()
                                    .filter(s -> s.getAccount() != null
                                            && accountId.equals(s.getAccount().getId())
                                            && s.getStatus() == status)
                                    .findFirst();
                        }
                        case "getReferenceById" -> seeds.get((UUID) args[0]);
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        case "toString" -> "InMemoryGameSeedRepository";
                        default -> null;
                    }
            );
        }

        @Bean
        DiceBetRepository diceBetRepository() {
            return (DiceBetRepository) Proxy.newProxyInstance(
                    DiceBetRepository.class.getClassLoader(),
                    new Class<?>[]{DiceBetRepository.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        case "toString" -> "StubDiceBetRepository";
                        default -> null;
                    }
            );
        }

        @Bean
        OutboxEventRepository outboxEventRepository() {
            return (OutboxEventRepository) Proxy.newProxyInstance(
                    OutboxEventRepository.class.getClassLoader(),
                    new Class<?>[]{OutboxEventRepository.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        case "toString" -> "StubOutboxEventRepository";
                        case "countByStatus" -> 0L;
                        case "findByStatus" -> List.of();
                        default -> null;
                    }
            );
        }

        @Bean
        ProcessedEventRepository processedEventRepository() {
            return stubRepo(ProcessedEventRepository.class);
        }

        @Bean
        AuditLogRepository auditLogRepository() {
            return stubRepo(AuditLogRepository.class);
        }

        @Bean
        DeadLetterEventRepository deadLetterEventRepository() {
            return stubRepo(DeadLetterEventRepository.class);
        }

        @Bean
        PlayerStatsRepository playerStatsRepository() {
            return stubRepo(PlayerStatsRepository.class);
        }

        @SuppressWarnings("unchecked")
        private static <T> T stubRepo(Class<T> repoInterface) {
            return (T) Proxy.newProxyInstance(
                    repoInterface.getClassLoader(),
                    new Class<?>[]{repoInterface},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        case "toString" -> repoInterface.getSimpleName() + "Stub";
                        case "count", "countByStatus" -> 0L;
                        case "findByStatus" -> List.of();
                        default -> null;
                    }
            );
        }

        @Bean
        BlackjackRoundRepository blackjackRoundRepository() {
            return (BlackjackRoundRepository) Proxy.newProxyInstance(
                    BlackjackRoundRepository.class.getClassLoader(),
                    new Class<?>[]{BlackjackRoundRepository.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "existsByAccountIdAndState" -> {
                            UUID accountId = (UUID) args[0];
                            BlackjackState state = (BlackjackState) args[1];
                            yield rounds.values().stream()
                                    .anyMatch(r -> r.getAccount() != null
                                            && accountId.equals(r.getAccount().getId())
                                            && r.getState() == state);
                        }
                        case "save", "saveAndFlush" -> {
                            BlackjackRound round = (BlackjackRound) args[0];
                            Instant now = Instant.now();
                            if (round.getCreatedAt() == null) {
                                round.setCreatedAt(now);
                            }
                            round.setUpdatedAt(now);
                            rounds.put(round.getId(), round);
                            yield round;
                        }
                        case "findByIdAndAccountId", "findByIdAndAccountIdForUpdate" -> {
                            UUID roundId = (UUID) args[0];
                            UUID accountId = (UUID) args[1];
                            yield Optional.ofNullable(rounds.get(roundId))
                                    .filter(r -> r.getAccount() != null && accountId.equals(r.getAccount().getId()));
                        }
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        case "toString" -> "InMemoryBlackjackRoundRepository";
                        default -> null;
                    }
            );
        }

        @Bean
        StringRedisTemplate stringRedisTemplate() {
            RedisConnectionFactory factory = (RedisConnectionFactory) Proxy.newProxyInstance(
                    RedisConnectionFactory.class.getClassLoader(),
                    new Class<?>[]{RedisConnectionFactory.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        case "toString" -> "StubRedisConnectionFactory";
                        default -> null;
                    }
            );
            Map<String, java.util.concurrent.atomic.AtomicLong> counters = new ConcurrentHashMap<>();
            @SuppressWarnings("unchecked")
            ValueOperations<String, String> valueOps = (ValueOperations<String, String>) Proxy.newProxyInstance(
                    ValueOperations.class.getClassLoader(),
                    new Class<?>[]{ValueOperations.class},
                    (proxy, method, args) -> {
                        if ("increment".equals(method.getName()) && args != null && args.length == 1) {
                            String key = String.valueOf(args[0]);
                            return counters.computeIfAbsent(key, ignored -> new java.util.concurrent.atomic.AtomicLong()).incrementAndGet();
                        }
                        return null;
                    }
            );
            return new StringRedisTemplate(factory) {
                @Override
                public ValueOperations<String, String> opsForValue() {
                    return valueOps;
                }

                @Override
                public Boolean expire(String key, java.time.Duration timeout) {
                    return Boolean.TRUE;
                }
            };
        }

        private static void setField(Object target, String fieldName, Object value) {
            try {
                Field field = target.getClass().getDeclaredField(fieldName);
                field.setAccessible(true);
                field.set(target, value);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Failed to set field " + fieldName, e);
            }
        }
    }
}

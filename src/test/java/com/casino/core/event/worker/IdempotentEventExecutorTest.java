package com.casino.core.event.worker;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IdempotentEventExecutorTest {

    private Map<String, ProcessedEvent> committedStore;
    private List<ProcessedEvent> uncommittedBuffer;
    private boolean throwIntegrityViolationOnSave;
    private boolean simulateConcurrentCommitBeforeCatch;
    private boolean rolledBack;
    private boolean committed;

    private IdempotentEventExecutor executor;

    @BeforeEach
    void setUp() {
        committedStore = new HashMap<>();
        uncommittedBuffer = new ArrayList<>();
        throwIntegrityViolationOnSave = false;
        simulateConcurrentCommitBeforeCatch = false;
        rolledBack = false;
        committed = false;

        ProcessedEventRepository repository = (ProcessedEventRepository) Proxy.newProxyInstance(
                ProcessedEventRepository.class.getClassLoader(),
                new Class<?>[]{ProcessedEventRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "existsByConsumerGroupAndEventId" -> {
                        String key = key((String) args[0], (UUID) args[1]);
                        boolean inCommitted = committedStore.containsKey(key);
                        boolean inBuffer = uncommittedBuffer.stream()
                                .anyMatch(e -> key(e.getConsumerGroup(), e.getEventId()).equals(key));
                        yield inCommitted || inBuffer;
                    }
                    case "saveAndFlush" -> {
                        ProcessedEvent event = (ProcessedEvent) args[0];
                        if (throwIntegrityViolationOnSave) {
                            if (simulateConcurrentCommitBeforeCatch) {
                                committedStore.put(key(event.getConsumerGroup(), event.getEventId()), event);
                            }
                            throw new DataIntegrityViolationException("duplicate key value violates unique constraint");
                        }
                        uncommittedBuffer.add(event);
                        yield event;
                    }
                    default -> throw new UnsupportedOperationException("Unexpected call: " + method.getName());
                }
        );

        AbstractPlatformTransactionManager txManager = new AbstractPlatformTransactionManager() {
            @Override
            protected Object doGetTransaction() {
                return new Object();
            }

            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
                uncommittedBuffer.clear();
                rolledBack = false;
                committed = false;
            }

            @Override
            protected void doCommit(DefaultTransactionStatus status) {
                for (ProcessedEvent event : uncommittedBuffer) {
                    committedStore.put(key(event.getConsumerGroup(), event.getEventId()), event);
                }
                uncommittedBuffer.clear();
                committed = true;
            }

            @Override
            protected void doRollback(DefaultTransactionStatus status) {
                uncommittedBuffer.clear();
                rolledBack = true;
            }
        };

        executor = new IdempotentEventExecutor(repository, txManager);
    }

    @Test
    void firstExecutionRunsWorkAndPersistsProcessedEvent() {
        UUID eventId = UUID.randomUUID();
        AtomicInteger workCount = new AtomicInteger();

        boolean executed = executor.executeIdempotently("audit-worker", eventId, "GameResolved", workCount::incrementAndGet);

        assertTrue(executed);
        assertTrue(committed);
        assertFalse(rolledBack);
        assertEquals(1, workCount.get());
        assertEquals(1, committedStore.size());
        ProcessedEvent saved = committedStore.get(key("audit-worker", eventId));
        assertEquals("GameResolved", saved.getEventType());
    }

    @Test
    void duplicateExecutionSkipsWorkAndReturnsFalse() {
        UUID eventId = UUID.randomUUID();
        AtomicInteger workCount = new AtomicInteger();

        assertTrue(executor.executeIdempotently("audit-worker", eventId, "GameResolved", workCount::incrementAndGet));
        assertFalse(executor.executeIdempotently("audit-worker", eventId, "GameResolved", workCount::incrementAndGet));
        assertEquals(1, workCount.get());
    }

    @Test
    void workExceptionRollsBackProcessedEventAndRethrows() {
        UUID eventId = UUID.randomUUID();

        assertThrows(
                IllegalStateException.class,
                () -> executor.executeIdempotently("audit-worker", eventId, "GameResolved", () -> {
                    throw new IllegalStateException("downstream failure");
                })
        );

        assertTrue(rolledBack);
        assertFalse(committed);
        assertTrue(committedStore.isEmpty());
    }

    @Test
    void concurrentDataIntegrityViolationReturnsFalseWhenAlreadyCommitted() {
        UUID eventId = UUID.randomUUID();
        throwIntegrityViolationOnSave = true;
        simulateConcurrentCommitBeforeCatch = true;
        AtomicInteger workCount = new AtomicInteger();

        boolean executed = executor.executeIdempotently("audit-worker", eventId, "GameResolved", workCount::incrementAndGet);

        assertFalse(executed);
        assertEquals(0, workCount.get());
    }

    @Test
    void realDataIntegrityViolationIsRethrownWhenNotCommitted() {
        UUID eventId = UUID.randomUUID();
        throwIntegrityViolationOnSave = true;
        simulateConcurrentCommitBeforeCatch = false;

        assertThrows(
                DataIntegrityViolationException.class,
                () -> executor.executeIdempotently("audit-worker", eventId, "GameResolved", () -> {
                })
        );
    }

    @Test
    void rejectsInvalidArguments() {
        UUID eventId = UUID.randomUUID();
        assertThrows(IllegalArgumentException.class, () -> executor.executeIdempotently(" ", eventId, "GameResolved", () -> {}));
        assertThrows(IllegalArgumentException.class, () -> executor.executeIdempotently("audit-worker", null, "GameResolved", () -> {}));
        assertThrows(IllegalArgumentException.class, () -> executor.executeIdempotently("audit-worker", eventId, "", () -> {}));
        assertThrows(IllegalArgumentException.class, () -> executor.executeIdempotently("audit-worker", eventId, "GameResolved", null));
    }

    private static String key(String group, UUID eventId) {
        return group + ":" + eventId;
    }
}

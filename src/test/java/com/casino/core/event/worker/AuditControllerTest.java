package com.casino.core.event.worker;

import com.casino.core.exception.GlobalExceptionHandler;
import com.casino.core.game.GameType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AuditControllerTest {

    private MockMvc mockMvc;
    private List<AuditLog> storedAuditLogs;
    private List<DeadLetterEvent> storedDeadLetters;

    @BeforeEach
    void setUp() {
        storedAuditLogs = new ArrayList<>();
        storedDeadLetters = new ArrayList<>();

        AuditLogRepository auditLogRepository = (AuditLogRepository) Proxy.newProxyInstance(
                AuditLogRepository.class.getClassLoader(),
                new Class<?>[]{AuditLogRepository.class},
                (proxy, method, args) -> {
                    if ("findByAccountIdOrderByOccurredAtDesc".equals(method.getName())) {
                        UUID accountId = (UUID) args[0];
                        Pageable pageable = (Pageable) args[1];
                        List<AuditLog> filtered = storedAuditLogs.stream()
                                .filter(log -> accountId.equals(log.getAccountId()))
                                .sorted(Comparator.comparing(AuditLog::getOccurredAt).reversed())
                                .toList();
                        int start = (int) Math.min(pageable.getOffset(), filtered.size());
                        int end = Math.min(start + pageable.getPageSize(), filtered.size());
                        return new PageImpl<>(filtered.subList(start, end), pageable, filtered.size());
                    }
                    throw new UnsupportedOperationException("Unexpected call: " + method.getName());
                }
        );

        DeadLetterEventRepository deadLetterEventRepository = (DeadLetterEventRepository) Proxy.newProxyInstance(
                DeadLetterEventRepository.class.getClassLoader(),
                new Class<?>[]{DeadLetterEventRepository.class},
                (proxy, method, args) -> {
                    if ("findAllByOrderByReceivedAtDesc".equals(method.getName())) {
                        Pageable pageable = (Pageable) args[0];
                        List<DeadLetterEvent> sorted = storedDeadLetters.stream()
                                .sorted(Comparator.comparing(DeadLetterEvent::getReceivedAt).reversed())
                                .toList();
                        int start = (int) Math.min(pageable.getOffset(), sorted.size());
                        int end = Math.min(start + pageable.getPageSize(), sorted.size());
                        return new PageImpl<>(sorted.subList(start, end), pageable, sorted.size());
                    }
                    throw new UnsupportedOperationException("Unexpected call: " + method.getName());
                }
        );

        AuditController controller = new AuditController(auditLogRepository, deadLetterEventRepository);

        ObjectMapper objectMapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper))
                .build();
    }

    @Test
    void endpointsReturn401WithoutSessionOrWithInvalidUuid() throws Exception {
        mockMvc.perform(get("/api/audit/events"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/audit/events").sessionAttr("account_id", "invalid-uuid"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/audit/dlq"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/audit/dlq").sessionAttr("account_id", "  "))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void getAuditEventsReturnsOnlyCallerScopedPaginatedEvents() throws Exception {
        UUID callerId = UUID.randomUUID();
        UUID otherId = UUID.randomUUID();

        AuditLog olderCaller = auditLog(callerId, GameType.DICE, Instant.parse("2026-12-07T07:00:00Z"));
        AuditLog newerCaller = auditLog(callerId, GameType.BLACKJACK, Instant.parse("2026-12-07T07:05:00Z"));
        AuditLog otherAccount = auditLog(otherId, GameType.DICE, Instant.parse("2026-12-07T07:10:00Z"));
        storedAuditLogs.addAll(List.of(olderCaller, newerCaller, otherAccount));

        mockMvc.perform(get("/api/audit/events")
                        .sessionAttr("account_id", callerId.toString())
                        .param("page", "0")
                        .param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].eventId").value(newerCaller.getEventId().toString()))
                .andExpect(jsonPath("$.content[0].gameType").value("BLACKJACK"));
    }

    @Test
    void getDeadLetterEventsReturnsPaginatedEntries() throws Exception {
        UUID callerId = UUID.randomUUID();

        DeadLetterEvent first = dlq("casino.stats.dlq", "casino.stats.dlq", Instant.parse("2026-12-07T07:00:00Z"));
        DeadLetterEvent second = dlq("casino.audit.dlq", "casino.audit.dlq", Instant.parse("2026-12-07T07:10:00Z"));
        storedDeadLetters.addAll(List.of(first, second));

        mockMvc.perform(get("/api/audit/dlq")
                        .sessionAttr("account_id", callerId.toString())
                        .param("page", "0")
                        .param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].id").value(second.getId().toString()))
                .andExpect(jsonPath("$.content[0].originalQueue").value("casino.audit.dlq"));
    }

    @Test
    void endpointsReturn400OnInvalidPagination() throws Exception {
        String validSession = UUID.randomUUID().toString();

        mockMvc.perform(get("/api/audit/events")
                        .sessionAttr("account_id", validSession)
                        .param("page", "-1"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/audit/events")
                        .sessionAttr("account_id", validSession)
                        .param("size", "0"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/audit/events")
                        .sessionAttr("account_id", validSession)
                        .param("size", "101"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/audit/dlq")
                        .sessionAttr("account_id", validSession)
                        .param("page", "-1"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/audit/dlq")
                        .sessionAttr("account_id", validSession)
                        .param("size", "0"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/audit/dlq")
                        .sessionAttr("account_id", validSession)
                        .param("size", "101"))
                .andExpect(status().isBadRequest());
    }

    private static AuditLog auditLog(UUID accountId, GameType gameType, Instant occurredAt) {
        AuditLog log = new AuditLog();
        log.setId(UUID.randomUUID());
        log.setEventId(UUID.randomUUID());
        log.setEventType("GameResolved");
        log.setAggregateId(UUID.randomUUID());
        log.setAccountId(accountId);
        log.setGameType(gameType);
        log.setPayloadJson("{\"gameType\":\"" + gameType + "\"}");
        log.setOccurredAt(occurredAt);
        log.setRecordedAt(occurredAt.plusSeconds(1));
        return log;
    }

    private static DeadLetterEvent dlq(String queue, String routingKey, Instant receivedAt) {
        DeadLetterEvent event = new DeadLetterEvent();
        event.setId(UUID.randomUUID());
        event.setOriginalQueue(queue);
        event.setRoutingKey(routingKey);
        event.setPayload("{\"bad\":true}");
        event.setErrorMessage("exhausted retries");
        event.setReceivedAt(receivedAt);
        return event;
    }
}

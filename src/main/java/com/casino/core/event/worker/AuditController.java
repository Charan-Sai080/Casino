package com.casino.core.event.worker;

import com.casino.core.controller.SessionAccountHelper;
import com.casino.core.event.worker.dto.AuditLogDto;
import com.casino.core.event.worker.dto.DeadLetterEventDto;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.SessionAttribute;

import java.util.UUID;

/**
 * Session-scoped REST endpoints for compliance audit logs and dead-letter event inspection.
 */
@RestController
@RequestMapping("/api/audit")
public class AuditController {

    private static final int MAX_PAGE_SIZE = 100;

    private final AuditLogRepository auditLogRepository;
    private final DeadLetterEventRepository deadLetterEventRepository;

    public AuditController(
            AuditLogRepository auditLogRepository,
            DeadLetterEventRepository deadLetterEventRepository
    ) {
        this.auditLogRepository = auditLogRepository;
        this.deadLetterEventRepository = deadLetterEventRepository;
    }

    @GetMapping("/events")
    public ResponseEntity<Page<AuditLogDto>> getAuditEvents(
            @SessionAttribute(name = "account_id", required = false) String accountIdStr,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {

        UUID accountId = SessionAccountHelper.parseAccountId(accountIdStr);
        if (accountId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        validatePagination(page, size);

        Page<AuditLogDto> result = auditLogRepository
                .findByAccountIdOrderByOccurredAtDesc(accountId, PageRequest.of(page, size))
                .map(AuditLogDto::from);
        return ResponseEntity.ok(result);
    }

    @GetMapping("/dlq")
    public ResponseEntity<Page<DeadLetterEventDto>> getDeadLetterEvents(
            @SessionAttribute(name = "account_id", required = false) String accountIdStr,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {

        UUID accountId = SessionAccountHelper.parseAccountId(accountIdStr);
        if (accountId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        validatePagination(page, size);

        Page<DeadLetterEventDto> result = deadLetterEventRepository
                .findAllByOrderByReceivedAtDesc(PageRequest.of(page, size))
                .map(DeadLetterEventDto::from);
        return ResponseEntity.ok(result);
    }

    private static void validatePagination(int page, int size) {
        if (page < 0) {
            throw new IllegalArgumentException("page must be greater than or equal to 0");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("size must be between 1 and " + MAX_PAGE_SIZE);
        }
    }
}

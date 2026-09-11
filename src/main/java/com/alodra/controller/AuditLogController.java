package com.alodra.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

import com.alodra.enums.AuditAction;
import com.alodra.dto.AuditLogDto;
import com.alodra.repository.AuditLogRepository;
import com.alodra.service.AuditLogService;
import com.alodra.enums.AuditTargetType;

/**
 * Read-only by design — intentionally no POST/PUT/PATCH/DELETE mapping exists here.
 * Rows are created exclusively by AuditLogService, called from within the business
 * operations it audits; nothing in this controller (or anywhere else) can create,
 * modify, or delete an audit row through the API.
 */
@RestController
@RequestMapping("/api/v1/admin/audit-logs")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class AuditLogController {

    private final AuditLogRepository auditLogRepository;

    @GetMapping
    public Page<AuditLogDto.Response> search(
            @RequestParam(required = false) AuditAction action,
            @RequestParam(required = false) AuditTargetType targetType,
            @RequestParam(required = false) UUID adminUserId,
            @RequestParam(required = false) String targetId,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @PageableDefault(size = 30) Pageable pageable
    ) {
        return auditLogRepository.search(action, targetType, adminUserId, targetId, from, to, pageable)
                .map(AuditLogDto.Response::from);
    }
}

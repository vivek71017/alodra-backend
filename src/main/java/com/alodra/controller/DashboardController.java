package com.alodra.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

import com.alodra.enums.AuditAction;
import com.alodra.service.AuditLogService;
import com.alodra.dto.DashboardDto;
import com.alodra.service.DashboardService;
import com.alodra.entity.Order;
import com.alodra.entity.Product;
import com.alodra.entity.Refund;
import com.alodra.entity.User;

/**
 * Read-only analytics for the admin dashboard (Phase 6). Deliberately its own
 * controller/service/DTO trio rather than folded into OrderController — the previous
 * 4-card /api/v1/admin/stats endpoint lived there only because it was small; this is a
 * genuinely separate concern (aggregation across Order/Refund/User/Product) and grows
 * its own package the same way payment, refund, and audit each did in earlier phases.
 *
 * Dashboard reads are NOT audit events — no AuditLogService call anywhere in this
 * class/service, matching the existing convention that only administrative MUTATIONS
 * (see AuditAction) are logged.
 */
@RestController
@RequestMapping("/api/v1/admin/dashboard")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class DashboardController {

    private final DashboardService dashboardService;

    /**
     * `range` defaults to LAST_30_DAYS. `from`/`to` are only read (and required) when
     * range=CUSTOM — see DashboardService#resolveRange, which rejects CUSTOM without
     * both.
     */
    @GetMapping
    public DashboardDto.DashboardResponse get(
            @RequestParam(defaultValue = "LAST_30_DAYS") DashboardDto.RangePreset range,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to
    ) {
        return dashboardService.getDashboard(range, from, to);
    }
}

package com.alodra.controller;

import com.alodra.enums.OrderStatus;
import com.alodra.enums.RefundStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

import com.alodra.service.PaymentAdminService;
import com.alodra.dto.PaymentDto;

/**
 * Read-only. The refund ACTION stays on RefundController
 * (POST /api/v1/admin/orders/{id}/refund) — this controller never triggers a refund
 * itself, per the instruction not to duplicate that endpoint. The frontend payment
 * detail page calls the existing RefundController endpoint directly when an admin
 * wants to issue a refund from there.
 */
@RestController
@RequestMapping("/api/v1/admin/payments")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class PaymentAdminController {

    private final PaymentAdminService paymentAdminService;

    @GetMapping
    public Page<PaymentDto.AdminListItem> list(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) OrderStatus orderStatus,
            @RequestParam(required = false) RefundStatus refundStatus,
            @RequestParam(required = false, defaultValue = "false") boolean unrefundedOnly,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @PageableDefault(size = 20) Pageable pageable
    ) {
        return paymentAdminService.search(q, orderStatus, refundStatus, unrefundedOnly, from, to, pageable);
    }

    /** id is the order id — see PaymentDto.AdminDetailResponse's javadoc for why there's
     *  no separate payment identifier in this application. */
    @GetMapping("/{id}")
    public PaymentDto.AdminDetailResponse detail(@PathVariable UUID id) {
        return paymentAdminService.detail(id);
    }
}

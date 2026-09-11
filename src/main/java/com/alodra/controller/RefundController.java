package com.alodra.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

import com.alodra.service.OrderService;
import com.alodra.dto.RefundDto;
import com.alodra.repository.RefundRepository;
import com.alodra.service.RefundService;

/**
 * Deliberately its own endpoint, not folded into the generic order-status-update
 * endpoint — see OrderService's ALLOWED_TRANSITIONS javadoc for why REFUNDED can no
 * longer be reached through that path at all.
 */
@RestController
@RequestMapping("/api/v1/admin/orders")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class RefundController {

    private final RefundService refundService;
    private final RefundRepository refundRepository;

    @PostMapping("/{id}/refund")
    public RefundDto.Response refund(Authentication authentication, @PathVariable UUID id,
                                      @Valid @RequestBody RefundDto.RefundRequest request) {
        UUID adminUserId = UUID.fromString((String) authentication.getPrincipal());
        return refundService.refund(id, request.reason(), adminUserId);
    }

    @GetMapping("/{id}/refunds")
    public List<RefundDto.Response> refundHistory(@PathVariable UUID id) {
        return refundRepository.findByOrderIdOrderByCreatedAtDesc(id).stream()
                .map(RefundDto.Response::from)
                .toList();
    }
}

package com.alodra.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.UUID;

import com.alodra.service.InvoiceService;
import com.alodra.entity.Order;
import com.alodra.dto.OrderDto;
import com.alodra.service.OrderService;
import com.alodra.enums.OrderStatus;
import com.alodra.config.SecurityConfig;

@RestController
@RequiredArgsConstructor
public class OrderController {

    private final OrderService orderService;
    private final InvoiceService invoiceService;

    // --- customer-facing: SecurityConfig requires authentication for all of /api/v1/orders/** ---

    @PostMapping("/api/v1/orders/checkout")
    @ResponseStatus(HttpStatus.CREATED)
    public OrderDto.Response checkout(Authentication authentication, @Valid @RequestBody OrderDto.CheckoutRequest request) {
        return orderService.checkout(currentUserId(authentication), request);
    }

    @GetMapping("/api/v1/orders")
    public Page<OrderDto.Response> myOrders(Authentication authentication, @PageableDefault(size = 20) Pageable pageable) {
        return orderService.listMyOrders(currentUserId(authentication), pageable);
    }

    @GetMapping("/api/v1/orders/{id}")
    public OrderDto.Response myOrder(Authentication authentication, @PathVariable UUID id) {
        return orderService.getMyOrder(currentUserId(authentication), id);
    }

    @GetMapping("/api/v1/orders/{id}/invoice")
    public ResponseEntity<byte[]> invoice(Authentication authentication, @PathVariable UUID id) {
        Order order = orderService.getOwnedOrderEntity(currentUserId(authentication), id);
        if (order.getStatus() == OrderStatus.PENDING_PAYMENT) {
            throw new IllegalArgumentException("An invoice is only available once payment is confirmed");
        }
        byte[] pdf = invoiceService.generateInvoice(order);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"invoice-" + id + ".pdf\"")
                .body(pdf);
    }

    // Public — no login required, verified by phone number instead. See SecurityConfig
    // for the permitAll rule and OrderService#track for the enumeration-safe lookup.
    @PostMapping("/api/v1/orders/track")
    public OrderDto.TrackResponse track(@Valid @RequestBody OrderDto.TrackRequest request) {
        return orderService.track(request);
    }

    // --- admin ---

    @GetMapping("/api/v1/admin/orders")
    @PreAuthorize("hasRole('ADMIN')")
    public Page<OrderDto.AdminListItem> allOrders(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) OrderStatus status,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @PageableDefault(size = 20) Pageable pageable) {
        return orderService.searchForAdmin(q, status, from, to, pageable);
    }

    @GetMapping("/api/v1/admin/orders/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public OrderDto.AdminDetailResponse adminOrderDetail(@PathVariable UUID id) {
        return orderService.getAdminOrderDetail(id);
    }

    @PatchMapping("/api/v1/admin/orders/{id}/status")
    @PreAuthorize("hasRole('ADMIN')")
    public OrderDto.Response updateStatus(Authentication authentication, @PathVariable UUID id,
                                           @Valid @RequestBody OrderDto.UpdateStatusRequest request) {
        return orderService.updateStatus(id, request.status(), currentUserId(authentication));
    }

    @GetMapping("/api/v1/admin/stats")
    @PreAuthorize("hasRole('ADMIN')")
    public java.util.Map<String, Object> stats() {
        return orderService.adminStats();
    }

    private UUID currentUserId(Authentication authentication) {
        return UUID.fromString((String) authentication.getPrincipal());
    }
}

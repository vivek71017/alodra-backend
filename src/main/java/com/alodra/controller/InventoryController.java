package com.alodra.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

import com.alodra.dto.InventoryDto;
import com.alodra.service.InventoryService;
import com.alodra.enums.InventoryStatus;

/**
 * Admin-only inventory management (Phase 7). Does not touch checkout, Razorpay, or any
 * order-lifecycle code — see InventoryService's javadoc for how stock changes made here
 * stay safe alongside the existing checkout/restock stock lifecycle.
 */
@RestController
@RequestMapping("/api/v1/admin/inventory")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class InventoryController {

    private final InventoryService inventoryService;

    @GetMapping
    public Page<InventoryDto.ListItem> list(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) InventoryStatus status,
            @PageableDefault(size = 20) Pageable pageable
    ) {
        return inventoryService.list(q, status, pageable);
    }

    @GetMapping("/{productId}")
    public InventoryDto.Detail get(@PathVariable UUID productId) {
        return inventoryService.getDetail(productId);
    }

    @GetMapping("/{productId}/movements")
    public Page<InventoryDto.MovementItem> movements(
            @PathVariable UUID productId,
            @PageableDefault(size = 20) Pageable pageable
    ) {
        return inventoryService.listMovements(productId, pageable);
    }

    @PostMapping("/{productId}/stock-in")
    public InventoryDto.StockResult stockIn(Authentication authentication, @PathVariable UUID productId,
                                             @Valid @RequestBody InventoryDto.StockInRequest request) {
        return inventoryService.stockIn(productId, request, adminId(authentication));
    }

    @PostMapping("/{productId}/stock-out")
    public InventoryDto.StockResult stockOut(Authentication authentication, @PathVariable UUID productId,
                                              @Valid @RequestBody InventoryDto.StockOutRequest request) {
        return inventoryService.stockOut(productId, request, adminId(authentication));
    }

    @PostMapping("/{productId}/adjust")
    public InventoryDto.StockResult adjust(Authentication authentication, @PathVariable UUID productId,
                                            @Valid @RequestBody InventoryDto.AdjustmentRequest request) {
        return inventoryService.adjust(productId, request, adminId(authentication));
    }

    private UUID adminId(Authentication authentication) {
        return UUID.fromString((String) authentication.getPrincipal());
    }
}

package com.alodra.service;

import com.alodra.enums.AuditAction;
import com.alodra.service.AuditLogService;
import com.alodra.enums.AuditTargetType;
import com.alodra.exception.ResourceNotFoundException;
import com.alodra.entity.Product;
import com.alodra.repository.ProductRepository;
import com.alodra.service.SettingsService;
import com.alodra.entity.User;
import com.alodra.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import com.alodra.dto.InventoryDto;
import com.alodra.entity.InventoryMovement;
import com.alodra.repository.InventoryMovementRepository;
import com.alodra.enums.InventoryStatus;
import com.alodra.enums.MovementType;

/**
 * Admin-initiated inventory operations (Phase 7). Does NOT touch the existing
 * checkout/restock stock lifecycle — OrderService#checkout/restock/
 * cancelAbandonedOrders/markRefunded already correctly decrement/restore
 * Product.stockQuantity with row-level locking; this class only adds a second,
 * independent set of write paths for manual admin stock changes, reusing the exact
 * same locking primitive (see applyLockedMovement's javadoc) so the two paths are
 * mutually safe against each other.
 */
@Service
@RequiredArgsConstructor
public class InventoryService {

    /** Same generic app_settings-backed key used by SettingsService.DEFAULTS. */
    private static final String THRESHOLD_KEY = "inventory.low_stock_threshold";
    private static final int THRESHOLD_FALLBACK = 5;

    private final ProductRepository productRepository;
    private final InventoryMovementRepository movementRepository;
    private final SettingsService settingsService;
    private final UserRepository userRepository;
    private final AuditLogService auditLogService;

    /**
     * Single source of truth for the low-stock threshold, shared with
     * DashboardService (Phase 6's low-stock panel) — both read this instead of either
     * hardcoding a number, so there is exactly one place this can be configured
     * (the admin Settings UI, via the existing generic PUT /api/v1/admin/settings/{key}
     * endpoint — no new settings endpoint needed for this).
     */
    @Transactional(readOnly = true)
    public int getLowStockThreshold() {
        String raw = settingsService.getByCategory("inventory").get(THRESHOLD_KEY);
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            // Defensive only — SettingsService.set() has no numeric validation of its
            // own (it's a generic string key-value store, shared by tax/shipping/
            // payment settings too), so a malformed value saved through the generic
            // settings endpoint should degrade to the documented default rather than
            // break every inventory/dashboard read.
            return THRESHOLD_FALLBACK;
        }
    }

    @Transactional(readOnly = true)
    public Page<InventoryDto.ListItem> list(String query, InventoryStatus status, Pageable pageable) {
        int threshold = getLowStockThreshold();
        String normalizedQuery = (query == null || query.isBlank()) ? null : query.trim();
        String statusParam = status == null ? null : status.name();
        return productRepository.searchInventory(normalizedQuery, statusParam, threshold, pageable)
                .map(p -> InventoryDto.ListItem.from(p, threshold));
    }

    @Transactional(readOnly = true)
    public InventoryDto.Detail getDetail(UUID productId) {
        Product product = productRepository.findById(productId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + productId));
        return InventoryDto.Detail.from(product, getLowStockThreshold());
    }

    @Transactional(readOnly = true)
    public Page<InventoryDto.MovementItem> listMovements(UUID productId, Pageable pageable) {
        if (!productRepository.existsById(productId)) {
            throw new ResourceNotFoundException("Product not found: " + productId);
        }
        Page<InventoryMovement> page = movementRepository.findByProductIdOrderByCreatedAtDesc(productId, pageable);

        // Batch-resolve admin emails for this page only (bounded by page size, e.g.
        // <=20) — not a per-row lookup. Mirrors DashboardService#buildRecentOrders.
        List<UUID> adminIds = page.getContent().stream().map(InventoryMovement::getCreatedBy).distinct().toList();
        Map<UUID, User> adminsById = adminIds.isEmpty()
                ? Map.of()
                : userRepository.findAllById(adminIds).stream().collect(Collectors.toMap(User::getId, u -> u));

        return page.map(m -> InventoryDto.MovementItem.from(m,
                adminsById.containsKey(m.getCreatedBy()) ? adminsById.get(m.getCreatedBy()).getEmail() : null));
    }

    @Transactional
    public InventoryDto.StockResult stockIn(UUID productId, InventoryDto.StockInRequest request, UUID adminUserId) {
        // request.quantity() is @Positive-validated (>0) before this is ever called.
        return applyMovement(productId, MovementType.STOCK_IN, request.quantity(), request.reason(), adminUserId);
    }

    @Transactional
    public InventoryDto.StockResult stockOut(UUID productId, InventoryDto.StockOutRequest request, UUID adminUserId) {
        // request.quantity() is @Positive-validated (>0); negated so it's a genuine
        // decrease, consistent with quantityChange's documented sign convention.
        return applyMovement(productId, MovementType.STOCK_OUT, -request.quantity(), request.reason(), adminUserId);
    }

    @Transactional
    public InventoryDto.StockResult adjust(UUID productId, InventoryDto.AdjustmentRequest request, UUID adminUserId) {
        Product product = productRepository.findByIdForUpdate(productId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + productId));
        // Absolute target (see AdjustmentRequest's javadoc) -> delta computed here
        // against the actual locked-and-read current stock, never a stale value from
        // before the lock was acquired.
        int delta = request.targetStock() - product.getStockQuantity();
        return applyLockedMovement(product, MovementType.ADJUSTMENT, delta, request.reason(), adminUserId);
    }

    private InventoryDto.StockResult applyMovement(UUID productId, MovementType type, int signedQuantity,
                                                     String reason, UUID adminUserId) {
        Product product = productRepository.findByIdForUpdate(productId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + productId));
        return applyLockedMovement(product, type, signedQuantity, reason, adminUserId);
    }

    /**
     * Shared stock-mutation path: validates, applies the change, saves the product, and
     * records the movement — all inside one @Transactional method, so nothing else can
     * observe or interleave with a half-applied change.
     *
     * Locking strategy (answers the "concurrency"/"transaction safety" requirement):
     * reuses ProductRepository#findByIdForUpdate — the SAME PESSIMISTIC_WRITE row lock
     * OrderService#checkout already takes for the exact same reason, not a new
     * mechanism. Every caller of this method (stockIn/stockOut/applyMovement/adjust)
     * acquires that lock BEFORE reading product.getStockQuantity(), so this makes an
     * admin stock change and a concurrent customer checkout for the same product
     * mutually exclusive at the database level: whichever transaction locks the row
     * first, the other blocks until the first commits or rolls back, then reads the
     * post-update stock — never a stale value, and never two writers computing
     * before/after against the same "before". This is what actually prevents
     * overselling or a negative stockQuantity under concurrent admin+customer activity.
     * products.stock_quantity also has a DB-level "chk_products_stock check (>= 0)"
     * constraint (V17) as a second line of defense if application logic were ever
     * bypassed.
     */
    private InventoryDto.StockResult applyLockedMovement(Product product, MovementType type, int signedQuantity,
                                                           String reason, UUID adminUserId) {
        int before = product.getStockQuantity();
        int after = before + signedQuantity;
        if (after < 0) {
            // Only reachable for STOCK_OUT (STOCK_IN only adds; ADJUSTMENT's target is
            // already @PositiveOrZero-validated so after == target can never be
            // negative) — see this method's caller-level javadoc.
            throw new IllegalArgumentException(
                    "Only " + before + " unit(s) of '" + product.getName() + "' in stock — cannot remove " + (-signedQuantity));
        }

        product.setStockQuantity(after);
        productRepository.save(product);

        InventoryMovement movement = new InventoryMovement();
        movement.setProductId(product.getId());
        movement.setMovementType(type);
        movement.setQuantityChange(signedQuantity);
        movement.setStockBefore(before);
        movement.setStockAfter(after);
        movement.setReason(reason);
        movement.setCreatedBy(adminUserId);
        InventoryMovement saved = movementRepository.save(movement);

        auditLogService.log(adminUserId, auditActionFor(type), AuditTargetType.INVENTORY_ITEM, product.getId().toString(),
                Map.of("stockQuantity", before),
                Map.of("stockQuantity", after, "movementType", type.name()));

        String adminEmail = userRepository.findById(adminUserId).map(User::getEmail).orElse(null);
        return new InventoryDto.StockResult(product.getId(), after, InventoryDto.MovementItem.from(saved, adminEmail));
    }

    private AuditAction auditActionFor(MovementType type) {
        return switch (type) {
            case STOCK_IN -> AuditAction.INVENTORY_STOCK_IN;
            case STOCK_OUT -> AuditAction.INVENTORY_STOCK_OUT;
            case ADJUSTMENT -> AuditAction.INVENTORY_ADJUSTED;
        };
    }
}

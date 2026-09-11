package com.alodra.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

import com.alodra.controller.InventoryController;
import com.alodra.repository.InventoryMovementRepository;
import com.alodra.enums.MovementType;
import com.alodra.service.OrderService;

/**
 * One row per manual admin stock change (STOCK_IN/STOCK_OUT/ADJUSTMENT) — append-only,
 * the same pattern as AuditLog (V18): no update/delete path exists anywhere in this
 * codebase (no such method on InventoryMovementRepository, InventoryController is
 * GET+POST-only, nothing ever calls save() on an existing row).
 *
 * This does NOT log stock changes made by the checkout/restock lifecycle
 * (OrderService#checkout/restock/cancelAbandonedOrders/markRefunded) — those are
 * ordinary order-driven inventory changes, already fully traceable through the
 * existing Order/OrderItem/AuditLog trail. Recording every sale as a second, separate
 * inventory-movement row would double-log the same event and make this table grow at
 * order volume instead of admin-action volume. This table is specifically the
 * admin-initiated stock-adjustment log Phase 7 introduces.
 *
 * productId is a raw UUID (no @ManyToOne) — the same choice already made for
 * Refund.orderId and OrderItem.productId elsewhere in this codebase: this is a log
 * table, not a compositional parent/child relationship, so there's no need to pull a
 * full Product graph through a lazy relation just to record which product changed.
 */
@Entity
@Table(name = "inventory_movements")
@Getter
@Setter
@NoArgsConstructor
public class InventoryMovement {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "product_id", nullable = false)
    private UUID productId;

    @Enumerated(EnumType.STRING)
    @Column(name = "movement_type", nullable = false, length = 16)
    private MovementType movementType;

    /** Signed: positive for STOCK_IN, negative for STOCK_OUT, either sign (or zero) for
     *  ADJUSTMENT (target - previous stock). Always equals stockAfter - stockBefore. */
    @Column(name = "quantity_change", nullable = false)
    private int quantityChange;

    @Column(name = "stock_before", nullable = false)
    private int stockBefore;

    @Column(name = "stock_after", nullable = false)
    private int stockAfter;

    @Column(length = 500)
    private String reason;

    /** No FK to users(id) — same reasoning as AuditLog.adminUserId: this history must
     *  outlive the admin account that created it. */
    @Column(name = "created_by", nullable = false)
    private UUID createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
    }
}

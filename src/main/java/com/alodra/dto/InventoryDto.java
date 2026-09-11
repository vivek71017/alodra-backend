package com.alodra.dto;

import com.alodra.entity.Product;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

import com.alodra.entity.InventoryMovement;
import com.alodra.service.InventoryService;
import com.alodra.enums.InventoryStatus;
import com.alodra.enums.MovementType;

public class InventoryDto {

    /**
     * Product has no SKU field anywhere in this codebase (confirmed by inspection of
     * Product/ProductDto) — slug is used as the closest existing unique, human-readable
     * identifier ("SKU / identifier if available" — a real SKU isn't).
     */
    public record ListItem(
            UUID productId,
            String name,
            String slug,
            String categoryName,
            int stockQuantity,
            InventoryStatus status,
            boolean active,
            Instant updatedAt
    ) {
        public static ListItem from(Product p, int threshold) {
            return new ListItem(p.getId(), p.getName(), p.getSlug(), p.getCategory().getName(),
                    p.getStockQuantity(), InventoryStatus.classify(p.getStockQuantity(), threshold),
                    p.isActive(), p.getUpdatedAt());
        }
    }

    public record Detail(
            UUID productId,
            String name,
            String slug,
            String categoryName,
            int stockQuantity,
            int lowStockThreshold,
            InventoryStatus status,
            boolean active,
            Instant updatedAt
    ) {
        public static Detail from(Product p, int threshold) {
            return new Detail(p.getId(), p.getName(), p.getSlug(), p.getCategory().getName(),
                    p.getStockQuantity(), threshold, InventoryStatus.classify(p.getStockQuantity(), threshold),
                    p.isActive(), p.getUpdatedAt());
        }
    }

    public record StockInRequest(
            @NotNull @Positive(message = "Quantity must be greater than zero") Integer quantity,
            @Size(max = 500) String reason
    ) {}

    public record StockOutRequest(
            @NotNull @Positive(message = "Quantity must be greater than zero") Integer quantity,
            @Size(max = 500) String reason
    ) {}

    /**
     * Absolute target stock, not a delta — per the spec's preference ("easier to
     * understand: current = 10, adjustment target = 25, movement = +15, new stock =
     * 25"). InventoryService computes the signed delta (target - current) itself and
     * records that as the movement's quantityChange; the admin only ever states the
     * target they counted/want, never has to do the subtraction themselves.
     */
    public record AdjustmentRequest(
            @NotNull @PositiveOrZero(message = "Target stock cannot be negative") Integer targetStock,
            @Size(max = 500) String reason
    ) {}

    public record MovementItem(
            UUID id,
            UUID productId,
            MovementType movementType,
            int quantityChange,
            int stockBefore,
            int stockAfter,
            String reason,
            UUID createdBy,
            String createdByEmail,
            Instant createdAt
    ) {
        public static MovementItem from(InventoryMovement m, String createdByEmail) {
            return new MovementItem(m.getId(), m.getProductId(), m.getMovementType(), m.getQuantityChange(),
                    m.getStockBefore(), m.getStockAfter(), m.getReason(), m.getCreatedBy(), createdByEmail,
                    m.getCreatedAt());
        }
    }

    public record StockResult(UUID productId, int stockQuantity, MovementItem movement) {}
}

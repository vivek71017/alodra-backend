package com.alodra.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public class CartDto {

    public record ItemResponse(
            UUID productId,
            String productName,
            String productSlug,
            int quantity,
            BigDecimal unitPrice,
            BigDecimal lineTotal
    ) {}

    public record Response(
            UUID cartId,
            List<ItemResponse> items,
            int totalItems,
            BigDecimal subtotal
    ) {}

    public record AddItemRequest(
            @NotNull UUID productId,
            @NotNull @Min(1) Integer quantity
    ) {}

    public record UpdateItemRequest(
            @NotNull @Min(0) Integer quantity  // 0 removes the item
    ) {}
}

package com.alodra.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

import java.math.BigDecimal;
import java.util.UUID;

import com.alodra.entity.Category;
import com.alodra.entity.Product;
import com.alodra.service.ProductService;

public class ProductDto {

    /** Small, read-only nested reference — enough for the storefront to display/filter/link
     *  a category without needing a second round-trip to /api/v1/categories. */
    public record CategoryRef(UUID id, String slug, String name) {
        public static CategoryRef from(com.alodra.entity.Category c) {
            return new CategoryRef(c.getId(), c.getSlug(), c.getName());
        }
    }

    // Response shape returned to clients — never expose the entity directly.
    public record Response(
            UUID id,
            String slug,
            String name,
            CategoryRef category,
            String activeIngredient,
            String activePercentage,
            String description,
            BigDecimal price,
            Integer stockQuantity,
            String imageUrl,
            boolean active,
            // Phase 12 — null/empty until a storefront-facing caller supplies real data
            // (see ProductService#attachStorefrontData); admin/write-response contexts
            // that call the plain from(Product) below don't pay for the extra queries
            // computing these needs, and don't need badges/ratings anyway.
            Double averageRating,
            long reviewCount,
            java.util.List<String> badges
    ) {
        public static Response from(Product p) {
            return new Response(
                    p.getId(), p.getSlug(), p.getName(), CategoryRef.from(p.getCategory()),
                    p.getActiveIngredient(), p.getActivePercentage(), p.getDescription(),
                    p.getPrice(), p.getStockQuantity(), p.getImageUrl(), p.isActive(),
                    null, 0L, java.util.List.of()
            );
        }

        /** Used for storefront listing/detail responses — see ProductService#attachStorefrontData. */
        public static Response withStorefrontData(Product p, Double averageRating, long reviewCount,
                                                    java.util.List<String> badges) {
            return new Response(
                    p.getId(), p.getSlug(), p.getName(), CategoryRef.from(p.getCategory()),
                    p.getActiveIngredient(), p.getActivePercentage(), p.getDescription(),
                    p.getPrice(), p.getStockQuantity(), p.getImageUrl(), p.isActive(),
                    averageRating, reviewCount, badges
            );
        }
    }

    public record CreateRequest(
            @NotBlank @jakarta.validation.constraints.Size(max = 160) String name,
            @NotBlank String categorySlug,
            @jakarta.validation.constraints.Size(max = 120) String activeIngredient,
            @jakarta.validation.constraints.Size(max = 16) String activePercentage,
            @jakarta.validation.constraints.Size(max = 500) String description,
            @NotNull @DecimalMin(value = "0.0", inclusive = false) BigDecimal price,
            @NotNull @PositiveOrZero Integer stockQuantity,
            String imageUrl
    ) {}

    public record UpdateRequest(
            @NotBlank @jakarta.validation.constraints.Size(max = 160) String name,
            @NotBlank String categorySlug,
            String activeIngredient,
            String activePercentage,
            @jakarta.validation.constraints.Size(max = 500) String description,
            @NotNull @DecimalMin(value = "0.0", inclusive = false) BigDecimal price,
            @NotNull @PositiveOrZero Integer stockQuantity,
            String imageUrl,
            boolean active
    ) {}
}

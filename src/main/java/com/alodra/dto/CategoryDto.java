package com.alodra.dto;

import jakarta.validation.constraints.NotBlank;

import java.util.UUID;

import com.alodra.entity.Category;

public class CategoryDto {

    public record CreateRequest(
            @NotBlank String name,
            String description,
            String imageUrl,
            int displayOrder
    ) {}

    public record UpdateRequest(
            @NotBlank String name,
            String description,
            String imageUrl,
            int displayOrder,
            boolean active
    ) {}

    public record Response(
            UUID id,
            String slug,
            String name,
            String description,
            String imageUrl,
            int displayOrder,
            boolean active
    ) {
        public static Response from(Category c) {
            return new Response(c.getId(), c.getSlug(), c.getName(), c.getDescription(),
                    c.getImageUrl(), c.getDisplayOrder(), c.isActive());
        }
    }

    /**
     * Admin-only view, adding activeProductCount so the admin UI can warn before
     * deactivating a category that still has active products under it (those products
     * stay orderable/directly linkable — deactivating a category only removes it from
     * public navigation/browse filters, it does not touch the products themselves — but
     * an admin should see that count before doing it by accident).
     */
    public record AdminResponse(
            UUID id,
            String slug,
            String name,
            String description,
            String imageUrl,
            int displayOrder,
            boolean active,
            long activeProductCount
    ) {
        public static AdminResponse from(Category c, long activeProductCount) {
            return new AdminResponse(c.getId(), c.getSlug(), c.getName(), c.getDescription(),
                    c.getImageUrl(), c.getDisplayOrder(), c.isActive(), activeProductCount);
        }
    }
}

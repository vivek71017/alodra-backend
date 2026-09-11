package com.alodra.dto;

import jakarta.validation.constraints.NotBlank;

import java.util.UUID;

import com.alodra.entity.Banner;

public class BannerDto {

    public record Request(
            @NotBlank String title,
            String subtitle,
            // Optional at creation, same as ProductDto.CreateRequest#imageUrl — the admin
            // flow creates the banner first, then uploads its image against the now-known
            // id (POST /api/v1/admin/banners/{id}/image), matching products. See
            // V23__banner_image_nullable.sql.
            String imageUrl,
            String linkUrl,
            int displayOrder,
            boolean active
    ) {}

    public record Response(
            UUID id,
            String title,
            String subtitle,
            String imageUrl,
            String linkUrl,
            int displayOrder,
            boolean active
    ) {
        public static Response from(Banner b) {
            return new Response(b.getId(), b.getTitle(), b.getSubtitle(), b.getImageUrl(),
                    b.getLinkUrl(), b.getDisplayOrder(), b.isActive());
        }
    }
}

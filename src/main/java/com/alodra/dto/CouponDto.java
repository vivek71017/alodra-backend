package com.alodra.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import com.alodra.entity.Coupon;
import com.alodra.enums.DiscountType;

public class CouponDto {

    public record CreateRequest(
            @NotBlank String code,
            @NotNull DiscountType discountType,
            @NotNull @DecimalMin(value = "0.0", inclusive = false) BigDecimal discountValue,
            BigDecimal minOrderAmount,
            Integer maxRedemptions,
            Instant expiresAt
    ) {}

    public record Response(
            UUID id,
            String code,
            DiscountType discountType,
            BigDecimal discountValue,
            BigDecimal minOrderAmount,
            Integer maxRedemptions,
            int timesRedeemed,
            Instant expiresAt,
            boolean active,
            Instant createdAt
    ) {
        public static Response from(Coupon c) {
            return new Response(c.getId(), c.getCode(), c.getDiscountType(), c.getDiscountValue(),
                    c.getMinOrderAmount(), c.getMaxRedemptions(), c.getTimesRedeemed(), c.getExpiresAt(), c.isActive(),
                    c.getCreatedAt());
        }
    }

    public record ValidateRequest(
            @NotBlank String code,
            @NotNull @DecimalMin("0.0") BigDecimal subtotal
    ) {}

    public record ValidateResponse(
            String code,
            BigDecimal discountAmount,
            BigDecimal newTotal
    ) {}
}

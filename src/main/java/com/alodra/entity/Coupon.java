package com.alodra.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import com.alodra.enums.DiscountType;

@Entity
@Table(name = "coupons")
@Getter
@Setter
@NoArgsConstructor
public class Coupon {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, unique = true, length = 40)
    private String code;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private DiscountType discountType;

    // For PERCENTAGE: a value like 10 means 10% off. For FIXED: a currency amount off.
    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal discountValue;

    @Column(name = "min_order_amount", precision = 10, scale = 2)
    private BigDecimal minOrderAmount;

    @Column(name = "max_redemptions")
    private Integer maxRedemptions; // null = unlimited

    @Column(name = "times_redeemed", nullable = false)
    private int timesRedeemed = 0;

    @Column(name = "expires_at")
    private Instant expiresAt; // null = never expires

    @Column(nullable = false)
    private boolean active = true;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
    }

    public boolean isValidFor(BigDecimal orderSubtotal) {
        if (!active) return false;
        if (expiresAt != null && expiresAt.isBefore(Instant.now())) return false;
        if (maxRedemptions != null && timesRedeemed >= maxRedemptions) return false;
        if (minOrderAmount != null && orderSubtotal.compareTo(minOrderAmount) < 0) return false;
        return true;
    }

    public BigDecimal computeDiscount(BigDecimal orderSubtotal) {
        BigDecimal discount = switch (discountType) {
            case PERCENTAGE -> orderSubtotal.multiply(discountValue).divide(BigDecimal.valueOf(100));
            case FIXED -> discountValue;
        };
        // Never discount below zero, and never below the actual order total.
        return discount.min(orderSubtotal).max(BigDecimal.ZERO);
    }
}

package com.alodra.coupon;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;

import com.alodra.entity.Coupon;
import com.alodra.enums.DiscountType;

class CouponTest {

    private Coupon percentageCoupon(BigDecimal value) {
        Coupon coupon = new Coupon();
        coupon.setCode("TEST10");
        coupon.setDiscountType(DiscountType.PERCENTAGE);
        coupon.setDiscountValue(value);
        coupon.setActive(true);
        return coupon;
    }

    private Coupon fixedCoupon(BigDecimal value) {
        Coupon coupon = new Coupon();
        coupon.setCode("FLAT100");
        coupon.setDiscountType(DiscountType.FIXED);
        coupon.setDiscountValue(value);
        coupon.setActive(true);
        return coupon;
    }

    @Test
    void isValidForRejectsAnInactiveCoupon() {
        Coupon coupon = percentageCoupon(new BigDecimal("10"));
        coupon.setActive(false);
        assertThat(coupon.isValidFor(new BigDecimal("500"))).isFalse();
    }

    @Test
    void isValidForRejectsAnExpiredCoupon() {
        Coupon coupon = percentageCoupon(new BigDecimal("10"));
        coupon.setExpiresAt(Instant.now().minus(1, ChronoUnit.DAYS));
        assertThat(coupon.isValidFor(new BigDecimal("500"))).isFalse();
    }

    @Test
    void isValidForAcceptsACouponThatExpiresInTheFuture() {
        Coupon coupon = percentageCoupon(new BigDecimal("10"));
        coupon.setExpiresAt(Instant.now().plus(1, ChronoUnit.DAYS));
        assertThat(coupon.isValidFor(new BigDecimal("500"))).isTrue();
    }

    @Test
    void isValidForRejectsWhenTheRedemptionLimitHasBeenReached() {
        Coupon coupon = percentageCoupon(new BigDecimal("10"));
        coupon.setMaxRedemptions(1);
        coupon.setTimesRedeemed(1);
        assertThat(coupon.isValidFor(new BigDecimal("500"))).isFalse();
    }

    @Test
    void isValidForAcceptsWhenBelowTheRedemptionLimit() {
        Coupon coupon = percentageCoupon(new BigDecimal("10"));
        coupon.setMaxRedemptions(5);
        coupon.setTimesRedeemed(4);
        assertThat(coupon.isValidFor(new BigDecimal("500"))).isTrue();
    }

    @Test
    void isValidForRejectsAnOrderBelowTheMinimumAmount() {
        Coupon coupon = percentageCoupon(new BigDecimal("10"));
        coupon.setMinOrderAmount(new BigDecimal("1000"));
        assertThat(coupon.isValidFor(new BigDecimal("999.99"))).isFalse();
    }

    @Test
    void isValidForAcceptsAnOrderExactlyAtTheMinimumAmount() {
        Coupon coupon = percentageCoupon(new BigDecimal("10"));
        coupon.setMinOrderAmount(new BigDecimal("1000"));
        assertThat(coupon.isValidFor(new BigDecimal("1000.00"))).isTrue();
    }

    @Test
    void isValidForWithNoMaxRedemptionsOrExpiryOrMinimumIsAlwaysValidWhileActive() {
        Coupon coupon = percentageCoupon(new BigDecimal("10"));
        assertThat(coupon.isValidFor(new BigDecimal("1"))).isTrue();
        assertThat(coupon.isValidFor(new BigDecimal("1000000"))).isTrue();
    }

    @Test
    void computeDiscountForPercentageAppliesThePercentOfSubtotal() {
        Coupon coupon = percentageCoupon(new BigDecimal("10"));
        assertThat(coupon.computeDiscount(new BigDecimal("500.00"))).isEqualByComparingTo("50.00");
    }

    @Test
    void computeDiscountForFixedNeverExceedsTheOrderSubtotal() {
        // A ₹1000 flat-discount coupon applied to a ₹300 order must discount ₹300, not
        // ₹1000 — this is what stops a coupon from ever creating a negative order total.
        Coupon coupon = fixedCoupon(new BigDecimal("1000.00"));
        assertThat(coupon.computeDiscount(new BigDecimal("300.00"))).isEqualByComparingTo("300.00");
    }

    @Test
    void computeDiscountForFixedBelowTheSubtotalAppliesInFull() {
        Coupon coupon = fixedCoupon(new BigDecimal("100.00"));
        assertThat(coupon.computeDiscount(new BigDecimal("500.00"))).isEqualByComparingTo("100.00");
    }

    @Test
    void computeDiscountNeverGoesBelowZero() {
        // Shouldn't occur via the admin create API in practice, but the entity method
        // itself must not produce a negative discount regardless of input.
        Coupon coupon = fixedCoupon(new BigDecimal("-50.00"));
        assertThat(coupon.computeDiscount(new BigDecimal("500.00"))).isEqualByComparingTo("0.00");
    }
}

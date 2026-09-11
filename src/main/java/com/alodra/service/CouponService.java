package com.alodra.service;

import com.alodra.enums.AuditAction;
import com.alodra.service.AuditLogService;
import com.alodra.enums.AuditTargetType;
import com.alodra.exception.ResourceNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;

import com.alodra.entity.Coupon;
import com.alodra.dto.CouponDto;
import com.alodra.repository.CouponRepository;

@Service
@RequiredArgsConstructor
public class CouponService {

    private final CouponRepository couponRepository;
    private final AuditLogService auditLogService;

    /** Looks up and validates a coupon against an order subtotal, or throws with a clear reason. */
    @Transactional(readOnly = true)
    public Coupon validate(String code, BigDecimal subtotal) {
        Coupon coupon = couponRepository.findByCodeIgnoreCase(code)
                .orElseThrow(() -> new IllegalArgumentException("Invalid coupon code"));
        if (!coupon.isValidFor(subtotal)) {
            throw new IllegalArgumentException("This coupon isn't valid for your order (expired, limit reached, or minimum not met)");
        }
        return coupon;
    }

    @Transactional
    public CouponDto.ValidateResponse validateAndPreview(CouponDto.ValidateRequest req) {
        Coupon coupon = validate(req.code(), req.subtotal());
        BigDecimal discount = coupon.computeDiscount(req.subtotal());
        return new CouponDto.ValidateResponse(coupon.getCode(), discount, req.subtotal().subtract(discount));
    }

    /**
     * Checkout-only entry point: locks the coupon row for the duration of the caller's
     * transaction, re-validates under the lock (a redemption count read before the lock
     * is stale the instant it's read), then redeems — so validate+redeem is atomic and
     * a maxRedemptions=1 coupon genuinely cannot be redeemed twice concurrently. This is
     * intentionally separate from {@link #validate} (used by the cart page's "preview
     * this coupon" call, which doesn't redeem anything and shouldn't pay for a row lock).
     */
    @Transactional
    public Coupon validateAndRedeem(String code, BigDecimal subtotal) {
        Coupon coupon = couponRepository.findByCodeIgnoreCaseForUpdate(code)
                .orElseThrow(() -> new IllegalArgumentException("Invalid coupon code"));
        if (!coupon.isValidFor(subtotal)) {
            throw new IllegalArgumentException("This coupon isn't valid for your order (expired, limit reached, or minimum not met)");
        }
        coupon.setTimesRedeemed(coupon.getTimesRedeemed() + 1);
        return couponRepository.save(coupon);
    }

    // ---------- admin ----------

    @Transactional
    public CouponDto.Response create(CouponDto.CreateRequest req) {
        return create(req, null);
    }

    @Transactional
    public CouponDto.Response create(CouponDto.CreateRequest req, UUID adminUserId) {
        if (couponRepository.existsByCodeIgnoreCase(req.code())) {
            throw new IllegalArgumentException("A coupon with that code already exists");
        }
        Coupon coupon = new Coupon();
        coupon.setCode(req.code().toUpperCase());
        coupon.setDiscountType(req.discountType());
        coupon.setDiscountValue(req.discountValue());
        coupon.setMinOrderAmount(req.minOrderAmount());
        coupon.setMaxRedemptions(req.maxRedemptions());
        coupon.setExpiresAt(req.expiresAt());
        CouponDto.Response created = CouponDto.Response.from(couponRepository.save(coupon));
        if (adminUserId != null) {
            auditLogService.log(adminUserId, AuditAction.COUPON_CREATED, AuditTargetType.COUPON,
                    created.id().toString(), null, created);
        }
        return created;
    }

    @Transactional(readOnly = true)
    public Page<CouponDto.Response> list(Pageable pageable) {
        return couponRepository.findAll(pageable).map(CouponDto.Response::from);
    }

    @Transactional
    public CouponDto.Response setActive(UUID id, boolean active) {
        return setActive(id, active, null);
    }

    @Transactional
    public CouponDto.Response setActive(UUID id, boolean active, UUID adminUserId) {
        Coupon coupon = couponRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Coupon not found: " + id));
        boolean wasActive = coupon.isActive();
        coupon.setActive(active);
        CouponDto.Response result = CouponDto.Response.from(coupon);
        if (adminUserId != null && wasActive != active) {
            AuditAction action = active ? AuditAction.COUPON_ENABLED : AuditAction.COUPON_DISABLED;
            auditLogService.log(adminUserId, action, AuditTargetType.COUPON, id.toString(),
                    java.util.Map.of("active", wasActive), java.util.Map.of("active", active));
        }
        return result;
    }
}

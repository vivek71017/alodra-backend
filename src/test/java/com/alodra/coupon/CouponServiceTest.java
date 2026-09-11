package com.alodra.coupon;

import com.alodra.enums.AuditAction;
import com.alodra.service.AuditLogService;
import com.alodra.exception.ResourceNotFoundException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.alodra.entity.Coupon;
import com.alodra.dto.CouponDto;
import com.alodra.repository.CouponRepository;
import com.alodra.service.CouponService;
import com.alodra.enums.DiscountType;

@ExtendWith(MockitoExtension.class)
class CouponServiceTest {

    @Mock private CouponRepository couponRepository;
    @Mock private AuditLogService auditLogService;

    @InjectMocks
    private CouponService couponService;

    @Test
    void validateAndRedeemIncrementsTheRedemptionCountThroughTheLockedLookup() {
        Coupon coupon = new Coupon();
        coupon.setId(UUID.randomUUID());
        coupon.setCode("SAVE10");
        coupon.setDiscountType(DiscountType.PERCENTAGE);
        coupon.setDiscountValue(new BigDecimal("10"));
        coupon.setActive(true);
        coupon.setTimesRedeemed(0);

        when(couponRepository.findByCodeIgnoreCaseForUpdate("SAVE10")).thenReturn(Optional.of(coupon));
        when(couponRepository.save(any(Coupon.class))).thenAnswer(inv -> inv.getArgument(0));

        Coupon result = couponService.validateAndRedeem("SAVE10", new BigDecimal("500"));

        assertThat(result.getTimesRedeemed()).isEqualTo(1);
        // The important structural fact: redemption goes through the row-LOCKING
        // lookup, never the plain findByCodeIgnoreCase — that's the entire concurrency
        // guarantee (see CouponConcurrencyTest for the actual race condition proof).
        verify(couponRepository).findByCodeIgnoreCaseForUpdate("SAVE10");
    }

    @Test
    void validateAndRedeemRejectsAnExhaustedCouponUnderTheLock() {
        Coupon coupon = new Coupon();
        coupon.setCode("ONEUSE");
        coupon.setDiscountType(DiscountType.FIXED);
        coupon.setDiscountValue(new BigDecimal("50"));
        coupon.setActive(true);
        coupon.setMaxRedemptions(1);
        coupon.setTimesRedeemed(1);

        when(couponRepository.findByCodeIgnoreCaseForUpdate("ONEUSE")).thenReturn(Optional.of(coupon));

        assertThatThrownBy(() -> couponService.validateAndRedeem("ONEUSE", new BigDecimal("500")))
                .isInstanceOf(IllegalArgumentException.class);
        verify(couponRepository, never()).save(any());
    }

    @Test
    void createRejectsADuplicateCode() {
        when(couponRepository.existsByCodeIgnoreCase("SAVE10")).thenReturn(true);
        var req = new CouponDto.CreateRequest("SAVE10", DiscountType.PERCENTAGE, new BigDecimal("10"), null, null, null);

        assertThatThrownBy(() -> couponService.create(req))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("already exists");
        verify(couponRepository, never()).save(any());
    }

    @Test
    void setActiveEmitsAnAuditEntryOnlyWhenTheStateActuallyChanges() {
        UUID adminId = UUID.randomUUID();
        Coupon coupon = new Coupon();
        coupon.setId(UUID.randomUUID());
        coupon.setCode("SAVE10");
        coupon.setDiscountType(DiscountType.PERCENTAGE);
        coupon.setDiscountValue(new BigDecimal("10"));
        coupon.setActive(true);
        when(couponRepository.findById(coupon.getId())).thenReturn(Optional.of(coupon));

        // No-op toggle (already active, "enable" again) — no audit event, matching
        // this suite's "read-only/no-op operations do not create unnecessary audit
        // records" requirement.
        couponService.setActive(coupon.getId(), true, adminId);
        verify(auditLogService, never()).log(any(), any(), any(), any(), any(), any());

        // A genuine state change DOES audit.
        couponService.setActive(coupon.getId(), false, adminId);
        verify(auditLogService).log(any(), org.mockito.ArgumentMatchers.eq(AuditAction.COUPON_DISABLED),
                any(), any(), any(), any());
    }

    @Test
    void setActiveRejectsAnUnknownCoupon() {
        UUID missingId = UUID.randomUUID();
        when(couponRepository.findById(missingId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> couponService.setActive(missingId, false))
                .isInstanceOf(ResourceNotFoundException.class);
    }
}

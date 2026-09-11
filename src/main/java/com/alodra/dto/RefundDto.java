package com.alodra.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import com.alodra.entity.Refund;
import com.alodra.service.RefundService;
import com.alodra.enums.RefundStatus;

public class RefundDto {

    /** No amount field, deliberately — full-refund-only, server-computed. See
     *  RefundService for why partial refunds aren't supported (no evidence anywhere
     *  in this codebase of a business need for them). */
    public record RefundRequest(
            @NotBlank @Size(max = 500) String reason
    ) {}

    public record Response(
            UUID id,
            UUID orderId,
            String razorpayPaymentId,
            String razorpayRefundId,
            BigDecimal amount,
            String currency,
            RefundStatus status,
            String reason,
            String failureReason,
            Instant createdAt,
            Instant updatedAt
    ) {
        public static Response from(Refund r) {
            return new Response(r.getId(), r.getOrderId(), r.getRazorpayPaymentId(), r.getRazorpayRefundId(),
                    r.getAmount(), r.getCurrency(), r.getStatus(), r.getReason(), r.getFailureReason(),
                    r.getCreatedAt(), r.getUpdatedAt());
        }
    }
}

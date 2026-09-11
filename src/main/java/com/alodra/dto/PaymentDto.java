package com.alodra.dto;

import com.alodra.enums.OrderStatus;
import com.alodra.dto.RefundDto;
import com.alodra.enums.RefundStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;


public class PaymentDto {

    public record RazorpayOrderResponse(
            UUID orderId,
            String razorpayOrderId,
            String razorpayKeyId,
            long amountPaise,
            String currency
    ) {}

    /**
     * There is no separate Payment entity in this application — a "payment" IS an
     * order, viewed through a payment-focused lens (Razorpay references, refund
     * status). orderId doubles as the identifier for this view; /admin/payments/{id}
     * on the frontend uses the order id directly.
     */
    public record AdminListItem(
            UUID orderId,
            UUID userId,
            String customerEmail,
            String customerPhone,
            String razorpayOrderId,
            String razorpayPaymentId,
            BigDecimal amount,
            OrderStatus orderStatus,
            /** null = no refund has ever been attempted for this order. */
            RefundStatus refundStatus,
            Instant createdAt,
            Instant updatedAt
    ) {}

    /** refunds is the full history (possibly empty), reusing RefundDto.Response exactly
     *  as returned by GET /admin/orders/{id}/refunds — not a duplicated shape. */
    public record AdminDetailResponse(
            UUID orderId,
            UUID userId,
            String customerEmail,
            String customerPhone,
            String razorpayOrderId,
            String razorpayPaymentId,
            BigDecimal amount,
            OrderStatus orderStatus,
            List<RefundDto.Response> refunds,
            Instant createdAt,
            Instant updatedAt
    ) {}
}

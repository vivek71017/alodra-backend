package com.alodra.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import com.alodra.service.RefundService;
import com.alodra.enums.RefundStatus;

/**
 * One row per refund attempt (not per order — an order could theoretically have more
 * than one row here if a FAILED attempt is followed by a later successful retry; a
 * REQUESTED or PROCESSING row blocks any new attempt until it resolves — see
 * RefundService). No card data, no API credentials, no secrets — razorpayPaymentId and
 * razorpayRefundId are references, the same kind of identifier already safely exposed
 * elsewhere in this codebase (Order.razorpayOrderId).
 */
@Entity
@Table(name = "refunds")
@Getter
@Setter
@NoArgsConstructor
public class Refund {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "order_id", nullable = false)
    private UUID orderId;

    @Column(name = "razorpay_payment_id", nullable = false, length = 255)
    private String razorpayPaymentId;

    @Column(name = "razorpay_refund_id", length = 255)
    private String razorpayRefundId;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal amount;

    @Column(nullable = false, length = 3)
    private String currency = "INR";

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private RefundStatus status;

    @Column(length = 500)
    private String reason;

    /** A short, safe, human-readable failure summary — never a raw Razorpay error
     *  object or anything that could carry a credential. */
    @Column(name = "failure_reason", length = 500)
    private String failureReason;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }
}

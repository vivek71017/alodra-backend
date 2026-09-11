package com.alodra.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.alodra.enums.OrderStatus;
import com.alodra.service.PaymentService;
import com.alodra.service.RefundService;
import com.alodra.entity.ShippingAddress;

@Entity
@Table(name = "orders", indexes = @Index(name = "idx_orders_user", columnList = "user_id"))
@Getter
@Setter
@NoArgsConstructor
public class Order {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private OrderStatus status;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal subtotal;

    @Column(name = "coupon_code", length = 40)
    private String couponCode;

    @Column(name = "discount_amount", nullable = false, precision = 10, scale = 2)
    private BigDecimal discountAmount = BigDecimal.ZERO;

    @Column(name = "shipping_fee", nullable = false, precision = 10, scale = 2)
    private BigDecimal shippingFee = BigDecimal.ZERO;

    // What's actually charged: subtotal - discountAmount + shippingFee. Stored (not just
    // computed) so order history reflects what was really paid even if shipping/coupon
    // rules change later.
    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal total;

    @Column(name = "razorpay_order_id", length = 255)
    private String razorpayOrderId;

    /** Captured from the verified payment.captured webhook payload (see
     *  PaymentService#markOrderPaidAndNotify). Nullable for orders paid before this
     *  column existed — RefundService resolves it lazily via a live Razorpay lookup
     *  for those, rather than assuming it's always present. */
    @Column(name = "razorpay_payment_id", length = 255)
    private String razorpayPaymentId;

    @Embedded
    private ShippingAddress shippingAddress;

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    private List<OrderItem> items = new ArrayList<>();

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
        updatedAt = createdAt;
        if (status == null) status = OrderStatus.PENDING_PAYMENT;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public void addItem(OrderItem item) {
        items.add(item);
        item.setOrder(this);
    }
}

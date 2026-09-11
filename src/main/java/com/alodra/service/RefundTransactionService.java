package com.alodra.service;

import com.alodra.exception.ResourceNotFoundException;
import com.alodra.entity.Order;
import com.alodra.repository.OrderRepository;
import com.alodra.service.OrderService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

import com.alodra.entity.Refund;
import com.alodra.repository.RefundRepository;
import com.alodra.enums.RefundStatus;

/**
 * Internal collaborator for RefundService — not meant to be called from a controller.
 * Split into its own bean (rather than being private methods on RefundService) purely
 * so each method below runs as its own independent, quickly-committing transaction with
 * a real Razorpay HTTP call happening in RefundService BETWEEN calls to these methods,
 * never inside one. Calling one's own @Transactional method via a plain `this.foo()`
 * self-invocation bypasses Spring's proxy and silently loses transactional behavior —
 * a real Spring gotcha, avoided here by making this a genuinely separate injected bean
 * rather than relying on self-injection.
 */
@Service
@RequiredArgsConstructor
public class RefundTransactionService {

    private final OrderRepository orderRepository;
    private final RefundRepository refundRepository;
    private final OrderService orderService;

    /**
     * Locks the order row for the duration of this short transaction. This is the
     * actual duplicate-refund guard: two concurrent refund attempts for the same order
     * cannot both pass this check and both create a REQUESTED row, because the second
     * one blocks here until the first commits (releasing the lock) — at which point the
     * second sees the first's now-committed REQUESTED row and is rejected by the
     * in-flight check below, before either ever reaches RefundService's Razorpay call.
     */
    @Transactional
    public Refund prepareRefundRequest(UUID orderId, String reason) {
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + orderId));

        if (!orderService.isRefundEligible(order.getStatus())) {
            throw new IllegalArgumentException(
                    "This order is not eligible for a refund (current status: " + order.getStatus() + ")");
        }

        refundRepository.findFirstByOrderIdAndStatusIn(orderId, List.of(RefundStatus.REQUESTED, RefundStatus.PROCESSING))
                .ifPresent(existing -> {
                    throw new IllegalStateException(
                            "A refund is already in progress for this order (started " + existing.getCreatedAt() + ")");
                });

        String paymentId = order.getRazorpayPaymentId();
        if (paymentId == null) {
            // Should not happen in the normal flow — RefundService resolves this via a
            // live Razorpay lookup (see ensurePaymentIdResolved) BEFORE calling this
            // method, specifically so that lookup never happens while this lock is held.
            throw new IllegalStateException(
                    "No Razorpay payment reference is recorded for this order — cannot proceed with a refund");
        }

        Refund refund = new Refund();
        refund.setOrderId(orderId);
        refund.setRazorpayPaymentId(paymentId);
        refund.setAmount(order.getTotal());
        refund.setCurrency("INR");
        refund.setStatus(RefundStatus.REQUESTED);
        refund.setReason(reason);
        return refundRepository.save(refund);
    }

    /**
     * Best-effort persistence of a payment id resolved via a live Razorpay lookup for an
     * order that predates the razorpay_payment_id column. Deliberately NOT locked —
     * writing the same resolved value twice under a benign race is harmless (last write
     * wins, both writes are the same correct value), and holding a lock across the
     * Razorpay lookup that produced this value would defeat the whole point of doing
     * that lookup outside a transaction in the first place.
     */
    @Transactional
    public void persistResolvedPaymentId(UUID orderId, String paymentId) {
        orderRepository.findById(orderId).ifPresent(order -> {
            order.setRazorpayPaymentId(paymentId);
            orderRepository.save(order);
        });
    }

    /**
     * Resolves a REQUESTED/PROCESSING refund to its final (or next-known) state. Only
     * SUCCEEDED triggers OrderService#markRefunded (order status + the one-and-only
     * restock call) — PROCESSING and FAILED never touch order state at all, exactly
     * per the acceptance criteria: a refund that hasn't been confirmed successful must
     * never be represented as one.
     */
    @Transactional
    public Refund resolveOutcome(UUID refundId, String razorpayRefundId, RefundStatus newStatus, String failureReason) {
        Refund refund = refundRepository.findById(refundId)
                .orElseThrow(() -> new IllegalStateException("Refund record disappeared mid-flight: " + refundId));
        refund.setRazorpayRefundId(razorpayRefundId);
        refund.setStatus(newStatus);
        refund.setFailureReason(failureReason);
        Refund saved = refundRepository.save(refund);
        if (newStatus == RefundStatus.SUCCEEDED) {
            orderService.markRefunded(refund.getOrderId());
        }
        return saved;
    }
}

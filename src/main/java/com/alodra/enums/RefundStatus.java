package com.alodra.enums;

import com.alodra.service.OrderService;

/**
 * REQUESTED: we've called (or are about to call) Razorpay and persisted a durable
 *   record of the attempt, but don't yet have a final answer.
 * PROCESSING: Razorpay accepted the refund but its own response indicated the refund
 *   itself is not yet final (Razorpay's "pending" status — typical for non-instant
 *   refund speeds). The order is NOT marked REFUNDED at this point.
 * SUCCEEDED: Razorpay has confirmed the refund completed. This is the only status that
 *   causes the order to become REFUNDED (see OrderService#markRefunded).
 * FAILED: the Razorpay call errored, or Razorpay's response itself indicated failure.
 *   The order's status is never touched.
 */
public enum RefundStatus {
    REQUESTED,
    PROCESSING,
    SUCCEEDED,
    FAILED
}

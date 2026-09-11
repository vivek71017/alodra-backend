package com.alodra.service;

import com.alodra.enums.AuditAction;
import com.alodra.service.AuditLogService;
import com.alodra.enums.AuditTargetType;
import com.alodra.exception.ResourceNotFoundException;
import com.alodra.entity.Order;
import com.alodra.repository.OrderRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

import com.alodra.config.RazorpayConfig;
import com.alodra.entity.Refund;
import com.alodra.dto.RefundDto;
import com.alodra.repository.RefundRepository;
import com.alodra.enums.RefundStatus;

/**
 * Real Razorpay refund workflow. Reuses the exact razorpayRestClient bean PaymentService
 * uses (same RazorpayConfig, same credentials, same base URL) — no second Razorpay
 * client, no duplicated configuration.
 *
 * Deliberately NOT @Transactional at the class or top-method level: the Razorpay HTTP
 * call must never happen while a database transaction (and the order-row lock taken
 * during RefundTransactionService#prepareRefundRequest) is open. Every DB-touching step
 * lives in RefundTransactionService as its own short, independent transaction; this
 * class only orchestrates the sequence and makes the actual external call in between.
 *
 * KNOWN RESIDUAL FAILURE MODE (documented rather than fully solved — see the Phase 4
 * report): if the Razorpay call itself succeeds but this process crashes or the
 * subsequent resolveOutcome() database write fails for an unrelated reason, the Refund
 * row is left at REQUESTED even though Razorpay actually processed the refund. A retry
 * from the admin will correctly be rejected by prepareRefundRequest's in-flight check
 * (not a duplicate refund — good), but nothing in this implementation automatically
 * reconciles that stuck REQUESTED row against Razorpay's real state. This is a support/
 * ops recovery gap, not a money-safety gap (no double refund, no false REFUNDED status)
 * — closing it fully would need either Razorpay webhook events for refunds (this app's
 * existing webhook handler only processes payment.captured today — see PaymentService)
 * or a scheduled reconciliation job, neither of which this phase implements.
 */
@Service
@RequiredArgsConstructor
public class RefundService {

    private static final Logger log = LoggerFactory.getLogger(RefundService.class);

    private final OrderRepository orderRepository;
    private final RefundRepository refundRepository;
    private final RefundTransactionService refundTransactionService;
    private final RestClient razorpayRestClient;
    private final AuditLogService auditLogService;
    private final ObjectMapper objectMapper;

    @Value("${razorpay.key-id}")
    private String razorpayKeyId;

    public RefundDto.Response refund(UUID orderId, String reason, UUID adminUserId) {
        if (razorpayKeyId == null || razorpayKeyId.isBlank()) {
            throw new IllegalStateException("Payments aren't configured on this server yet.");
        }

        ensurePaymentIdResolved(orderId);

        Refund refund = refundTransactionService.prepareRefundRequest(orderId, reason);

        auditLogService.log(adminUserId, AuditAction.REFUND_REQUESTED, AuditTargetType.ORDER, orderId.toString(),
                null, Map.of("refundId", refund.getId().toString(), "amount", refund.getAmount().toString(), "reason", reason));

        long amountPaise = refund.getAmount().multiply(BigDecimal.valueOf(100)).longValueExact();
        Map<String, Object> requestBody = Map.of(
                "amount", amountPaise,
                "notes", Map.of("reason", reason, "orderId", orderId.toString())
        );

        Map<?, ?> razorpayResponse;
        try {
            razorpayResponse = razorpayRestClient.post()
                    .uri("/payments/{paymentId}/refund", refund.getRazorpayPaymentId())
                    .body(requestBody)
                    .retrieve()
                    .body(Map.class);
        } catch (RestClientException e) {
            log.error("Razorpay refund call failed for order {} (refund {})", orderId, refund.getId(), e);
            refundTransactionService.resolveOutcome(refund.getId(), null, RefundStatus.FAILED,
                    "Razorpay refund request failed");
            auditLogService.log(adminUserId, AuditAction.REFUND_FAILED, AuditTargetType.ORDER, orderId.toString(),
                    null, Map.of("refundId", refund.getId().toString(), "reason", "Razorpay refund request failed"));
            throw new IllegalStateException("Could not process the refund with Razorpay. Please try again shortly.");
        }

        String razorpayRefundId = razorpayResponse != null ? (String) razorpayResponse.get("id") : null;
        String rawStatus = razorpayResponse != null ? String.valueOf(razorpayResponse.get("status")) : null;

        if (razorpayRefundId == null) {
            refundTransactionService.resolveOutcome(refund.getId(), null, RefundStatus.FAILED,
                    "Razorpay did not return a refund id");
            auditLogService.log(adminUserId, AuditAction.REFUND_FAILED, AuditTargetType.ORDER, orderId.toString(),
                    null, Map.of("refundId", refund.getId().toString(), "reason", "Razorpay did not return a refund id"));
            throw new IllegalStateException("Razorpay did not confirm the refund. Please check and try again.");
        }

        // Conservative by design: only an explicit "processed" counts as success.
        // Anything else (pending, null, an unrecognized value) is treated as still
        // processing, never as a silent success — see this class's javadoc and
        // RefundStatus's own doc comment for why.
        RefundStatus resolvedStatus = "processed".equals(rawStatus) ? RefundStatus.SUCCEEDED : RefundStatus.PROCESSING;

        Refund resolved = refundTransactionService.resolveOutcome(refund.getId(), razorpayRefundId, resolvedStatus, null);

        if (resolvedStatus == RefundStatus.SUCCEEDED) {
            auditLogService.log(adminUserId, AuditAction.REFUND_SUCCEEDED, AuditTargetType.ORDER, orderId.toString(),
                    null, Map.of("refundId", refund.getId().toString(), "razorpayRefundId", razorpayRefundId,
                            "amount", refund.getAmount().toString()));
        }
        // PROCESSING intentionally has no dedicated audit event — see AuditAction's
        // three-event list (REQUESTED/SUCCEEDED/FAILED). The refunds table itself
        // already records this intermediate state for anyone who needs to see it.

        return RefundDto.Response.from(resolved);
    }

    /**
     * For orders that predate the razorpay_payment_id column: resolves it via a live
     * lookup against Razorpay's own records, then persists it — a one-time backfill for
     * that specific order, not a dependency of every refund call once resolved. Runs
     * with no DB lock held, entirely before RefundService ever calls
     * prepareRefundRequest (which is what actually takes the order-row lock).
     */
    private void ensurePaymentIdResolved(UUID orderId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + orderId));

        if (order.getRazorpayPaymentId() != null) {
            return;
        }
        if (order.getRazorpayOrderId() == null) {
            // Nothing to look up — prepareRefundRequest's own null-check will reject
            // this order with a clear message shortly after.
            return;
        }

        Map<?, ?> response;
        try {
            response = razorpayRestClient.get()
                    .uri("/orders/{razorpayOrderId}/payments", order.getRazorpayOrderId())
                    .retrieve()
                    .body(Map.class);
        } catch (RestClientException e) {
            log.warn("Could not look up Razorpay payments for order {} while resolving a missing payment id", orderId, e);
            return; // let prepareRefundRequest's own check surface the clear error
        }

        if (response == null) {
            return;
        }

        JsonNode root = objectMapper.valueToTree(response);
        for (JsonNode item : root.path("items")) {
            if ("captured".equals(item.path("status").asText())) {
                String paymentId = item.path("id").asText(null);
                if (paymentId != null) {
                    refundTransactionService.persistResolvedPaymentId(orderId, paymentId);
                    return;
                }
            }
        }
        log.warn("No captured payment found via Razorpay lookup for order {}", orderId);
    }
}

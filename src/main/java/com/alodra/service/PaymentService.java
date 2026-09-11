package com.alodra.service;

import com.alodra.service.EmailService;
import com.alodra.exception.ResourceNotFoundException;
import com.alodra.entity.Order;
import com.alodra.entity.OrderItem;
import com.alodra.repository.OrderRepository;
import com.alodra.enums.OrderStatus;
import com.alodra.service.SettingsService;
import com.alodra.entity.User;
import com.alodra.repository.UserRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

import com.alodra.dto.PaymentDto;

/**
 * Razorpay-only — Stripe support was removed by business decision (single gateway,
 * simpler to operate and reconcile). If Stripe is ever needed again, the git history
 * before this file's removal has a working implementation to restore from; this isn't
 * written to make re-adding it easy, since "easy to re-add a removed integration" and
 * "clean single-gateway code" pull in opposite directions.
 */
@Service
@RequiredArgsConstructor
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    private final OrderRepository orderRepository;
    private final UserRepository userRepository;
    private final EmailService emailService;
    private final SettingsService settingsService;
    private final RestClient razorpayRestClient;
    private final ObjectMapper objectMapper;

    @Value("${razorpay.key-id}")
    private String razorpayKeyId;

    @Value("${razorpay.key-secret}")
    private String razorpayKeySecret;

    @Value("${razorpay.webhook-secret}")
    private String razorpayWebhookSecret;

    @Transactional
    public PaymentDto.RazorpayOrderResponse createRazorpayOrder(UUID userId, UUID orderId) {
        if (razorpayKeyId == null || razorpayKeyId.isBlank()) {
            throw new IllegalStateException("Payments aren't configured on this server yet.");
        }

        Order order = orderRepository.findByIdAndUserId(orderId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + orderId));

        if (order.getStatus() != OrderStatus.PENDING_PAYMENT) {
            throw new IllegalArgumentException("This order is not awaiting payment (status: " + order.getStatus() + ")");
        }

        // First real consumer of this setting — previously present in the admin
        // settings UI/API but never read anywhere (confirmed by a repo-wide grep during
        // the Phase 4 inspection). An admin toggling this off now actually blocks new
        // payment-order creation, matching what the toggle has always implied it does.
        // Checked after the ownership/status guards above (not before) so an invalid
        // order request is still rejected for the right reason regardless of this
        // setting's value.
        String enabledValue = settingsService.getByCategory("payment").get("payment.razorpay_enabled");
        if ("false".equalsIgnoreCase(enabledValue)) {
            throw new IllegalStateException("Payments are currently disabled. Please try again later.");
        }

        long amountPaise = order.getTotal().multiply(BigDecimal.valueOf(100)).longValueExact();

        if (order.getRazorpayOrderId() != null) {
            return new PaymentDto.RazorpayOrderResponse(order.getId(), order.getRazorpayOrderId(), razorpayKeyId, amountPaise, "INR");
        }

        Map<String, Object> requestBody = Map.of(
                "amount", amountPaise,
                "currency", "INR",
                "receipt", order.getId().toString()
        );

        Map<?, ?> razorpayResponse;
        try {
            razorpayResponse = razorpayRestClient.post()
                    .uri("/orders")
                    .body(requestBody)
                    .retrieve()
                    .body(Map.class);
        } catch (RestClientException e) {
            log.error("Razorpay order creation failed for order {}", orderId, e);
            throw new IllegalStateException("Could not initiate payment. Please try again.");
        }

        String razorpayOrderId = razorpayResponse != null ? (String) razorpayResponse.get("id") : null;
        if (razorpayOrderId == null) {
            throw new IllegalStateException("Razorpay did not return an order id. Please try again.");
        }

        order.setRazorpayOrderId(razorpayOrderId);
        orderRepository.save(order);

        return new PaymentDto.RazorpayOrderResponse(order.getId(), razorpayOrderId, razorpayKeyId, amountPaise, "INR");
    }

    /**
     * Verifies X-Razorpay-Signature (HMAC-SHA256 of the raw body, hex-encoded) before
     * trusting the payload — without this, anyone could POST a fake "payment captured"
     * event and get an order marked paid for free.
     */
    @Transactional
    public void handleRazorpayWebhook(String payload, String signatureHeader) {
        if (razorpayWebhookSecret == null || razorpayWebhookSecret.isBlank()) {
            log.warn("Received a Razorpay webhook call but no webhook secret is configured — rejecting");
            throw new IllegalStateException("Razorpay webhook is not configured on this server.");
        }
        if (signatureHeader == null || !constantTimeEquals(signatureHeader, hmacSha256Hex(payload, razorpayWebhookSecret))) {
            log.warn("Rejected Razorpay webhook call with invalid signature");
            throw new IllegalArgumentException("Invalid signature");
        }

        JsonNode root;
        try {
            root = objectMapper.readTree(payload);
        } catch (Exception e) {
            throw new IllegalArgumentException("Malformed webhook payload");
        }

        String event = root.path("event").asText();
        if (!"payment.captured".equals(event)) {
            return; // ignore other event types (authorized, failed, refunded, etc. for now)
        }

        String razorpayOrderId = root.path("payload").path("payment").path("entity").path("order_id").asText(null);
        if (razorpayOrderId == null) {
            return;
        }
        String razorpayPaymentId = root.path("payload").path("payment").path("entity").path("id").asText(null);

        orderRepository.findByRazorpayOrderIdForUpdate(razorpayOrderId)
                .ifPresentOrElse(order -> markOrderPaidAndNotify(order, razorpayPaymentId),
                        () -> log.warn("Received payment.captured for unknown Razorpay order {}", razorpayOrderId));
    }

    /**
     * Idempotent — a webhook can legitimately arrive more than once, so an already-PAID
     * order is a silent no-op, not an error (and critically, we don't want to re-send the
     * confirmation email on a duplicate delivery). razorpayPaymentId is captured here —
     * needed for RefundService's refund API call later, which is keyed by payment id,
     * not order id (see Order#razorpayPaymentId's javadoc for why this exists at all).
     *
     * Production-readiness hardening: the caller now looks this order up via
     * findByRazorpayOrderIdForUpdate (a row lock), not a plain unlocked read — this
     * closes a race against OrderService#cancelAbandonedOrders, which used to be able
     * to blindly overwrite this method's PAID/razorpayPaymentId write if its cleanup
     * pass landed in between this method's read and write. See that method's javadoc
     * for the full scenario this prevents.
     */
    private void markOrderPaidAndNotify(Order order, String razorpayPaymentId) {
        if (order.getStatus() != OrderStatus.PENDING_PAYMENT) {
            return;
        }
        order.setStatus(OrderStatus.PAID);
        if (razorpayPaymentId != null) {
            order.setRazorpayPaymentId(razorpayPaymentId);
        }
        orderRepository.save(order);

        // Phone-only accounts (audit's Phone+OTP work) have no email on file — order
        // confirmation is email-only today, so this gracefully skips rather than NPEs.
        // The customer still sees their order in "My Orders" and gets the SMS
        // order-status update (SmsNotificationService, triggered from OrderService's
        // status transitions using the shipping address's phone, not the account's).
        userRepository.findById(order.getUserId())
                .filter(user -> user.getEmail() != null)
                .ifPresent(user ->
                        emailService.sendOrderConfirmation(user.getEmail(), order.getId().toString().substring(0, 8),
                                buildItemsHtml(order), order.getTotal().toString()));
    }

    private String buildItemsHtml(Order order) {
        StringBuilder rows = new StringBuilder();
        for (OrderItem item : order.getItems()) {
            rows.append("<tr><td style=\"padding:4px 0;color:#1C201A;\">")
                    .append(item.getProductName()).append(" ×").append(item.getQuantity())
                    .append("</td><td style=\"padding:4px 0;text-align:right;color:#1C201A;\">₹")
                    .append(item.lineTotal()).append("</td></tr>");
        }
        return rows.toString();
    }

    private String hmacSha256Hex(String payload, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] hash = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", e); // never happens on a standard JVM
        }
    }

    private boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}

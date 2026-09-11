package com.alodra.payment;

import com.alodra.service.EmailService;
import com.alodra.exception.ResourceNotFoundException;
import com.alodra.entity.Order;
import com.alodra.repository.OrderRepository;
import com.alodra.enums.OrderStatus;
import com.alodra.service.SettingsService;
import com.alodra.repository.UserRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.alodra.service.OrderService;
import com.alodra.service.PaymentService;

/**
 * Covers the guard clauses that run before any Razorpay API call, plus (as of this
 * testing/verification pass) the webhook handler's signature validation and
 * idempotency — the highest-value untested surface in this class, since it's the ONLY
 * trusted path by which an order becomes PAID (see OrderService's ALLOWED_TRANSITIONS
 * javadoc). Exercising the actual outbound HTTP call to Razorpay (createRazorpayOrder's
 * success path) would require a live/sandboxed account or mocking RestClient's fluent
 * chain, which is awkward to do cleanly — still out of scope, unchanged from before this
 * pass.
 */
@ExtendWith(MockitoExtension.class)
class PaymentServiceTest {

    private static final String WEBHOOK_SECRET = "test-webhook-secret-not-a-real-credential";

    @Mock private OrderRepository orderRepository;
    @Mock private UserRepository userRepository;
    @Mock private EmailService emailService;
    @Mock private SettingsService settingsService;

    @InjectMocks
    private PaymentService paymentService;

    private final UUID userId = UUID.randomUUID();
    private final UUID orderId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        // @Value fields aren't populated outside a Spring context — set a non-blank key
        // so the "payments not configured" guard doesn't short-circuit these tests before
        // they reach the ownership/status checks they're actually meant to exercise.
        ReflectionTestUtils.setField(paymentService, "razorpayKeyId", "rzp_test_fake_key_for_unit_tests");
        ReflectionTestUtils.setField(paymentService, "razorpayWebhookSecret", WEBHOOK_SECRET);
        // A real ObjectMapper (not a mock) — the webhook handler actually parses JSON,
        // and mocking that out would just be re-testing Mockito, not this class.
        ReflectionTestUtils.setField(paymentService, "objectMapper", new ObjectMapper());
    }

    @Test
    void rejectsRazorpayOrderCreationForOrderNotBelongingToCaller() {
        when(orderRepository.findByIdAndUserId(orderId, userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> paymentService.createRazorpayOrder(userId, orderId))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void rejectsRazorpayOrderCreationForOrderThatIsNotPendingPayment() {
        Order order = new Order();
        order.setId(orderId);
        order.setUserId(userId);
        order.setStatus(OrderStatus.PAID);
        order.setSubtotal(new BigDecimal("549.00"));
        order.setTotal(new BigDecimal("549.00"));
        when(orderRepository.findByIdAndUserId(orderId, userId)).thenReturn(Optional.of(order));

        assertThatThrownBy(() -> paymentService.createRazorpayOrder(userId, orderId))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not awaiting payment");
    }

    @Test
    void rejectsWhenRazorpayIsNotConfigured() {
        ReflectionTestUtils.setField(paymentService, "razorpayKeyId", "");

        assertThatThrownBy(() -> paymentService.createRazorpayOrder(userId, orderId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not configured");
    }

    // ---------- Razorpay webhook: signature validation ----------

    private String sign(String payload) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void webhookRejectsAnInvalidSignature() {
        String payload = "{\"event\":\"payment.captured\"}";

        assertThatThrownBy(() -> paymentService.handleRazorpayWebhook(payload, "not-the-real-signature"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid signature");
        // Rejected before the payload is even looked at — no order lookup happens.
        verify(orderRepository, never()).findByRazorpayOrderIdForUpdate(any());
    }

    @Test
    void webhookRejectsATamperedPayloadEvenWithASignatureFromADifferentPayload() throws Exception {
        String originalPayload = "{\"event\":\"payment.captured\",\"payload\":{\"payment\":{\"entity\":{\"id\":\"pay_xyz\",\"order_id\":\"order_abc\"}}}}";
        String signatureForOriginal = sign(originalPayload);
        // Same signature, but the body an attacker actually sends has been changed —
        // e.g. swapping in a different order_id to mark someone else's order paid.
        String tamperedPayload = originalPayload.replace("order_abc", "order_someone_elses");

        assertThatThrownBy(() -> paymentService.handleRazorpayWebhook(tamperedPayload, signatureForOriginal))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid signature");
        verify(orderRepository, never()).findByRazorpayOrderIdForUpdate(any());
    }

    @Test
    void webhookRejectsWhenNoSecretIsConfigured() {
        ReflectionTestUtils.setField(paymentService, "razorpayWebhookSecret", "");

        assertThatThrownBy(() -> paymentService.handleRazorpayWebhook("{}", "whatever"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not configured");
    }

    @Test
    void webhookIgnoresNonPaymentCapturedEventsEvenWithAValidSignature() throws Exception {
        String payload = "{\"event\":\"payment.failed\"}";
        String signature = sign(payload);

        paymentService.handleRazorpayWebhook(payload, signature);

        verify(orderRepository, never()).findByRazorpayOrderIdForUpdate(any());
    }

    // ---------- Razorpay webhook: business effect + idempotency ----------

    @Test
    void webhookMarksAPendingOrderPaidOnAValidSignedPaymentCapturedEvent() throws Exception {
        Order order = new Order();
        order.setId(orderId);
        order.setUserId(userId);
        order.setStatus(OrderStatus.PENDING_PAYMENT);
        order.setRazorpayOrderId("order_abc123");
        order.setSubtotal(new BigDecimal("549.00"));
        order.setTotal(new BigDecimal("549.00"));

        String payload = "{\"event\":\"payment.captured\",\"payload\":{\"payment\":{\"entity\":{\"id\":\"pay_xyz\",\"order_id\":\"order_abc123\"}}}}";
        String signature = sign(payload);

        when(orderRepository.findByRazorpayOrderIdForUpdate("order_abc123")).thenReturn(Optional.of(order));
        when(userRepository.findById(userId)).thenReturn(Optional.empty());

        paymentService.handleRazorpayWebhook(payload, signature);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.PAID);
        assertThat(order.getRazorpayPaymentId()).isEqualTo("pay_xyz");
        verify(orderRepository).save(order);
    }

    @Test
    void webhookIsIdempotentForAnAlreadyPaidOrder() throws Exception {
        // Simulates a duplicate webhook delivery — Razorpay (like most webhook
        // providers) does not guarantee exactly-once delivery.
        Order order = new Order();
        order.setId(orderId);
        order.setUserId(userId);
        order.setStatus(OrderStatus.PAID);
        order.setRazorpayOrderId("order_abc123");
        order.setRazorpayPaymentId("pay_original");
        order.setSubtotal(new BigDecimal("549.00"));
        order.setTotal(new BigDecimal("549.00"));

        String payload = "{\"event\":\"payment.captured\",\"payload\":{\"payment\":{\"entity\":{\"id\":\"pay_xyz\",\"order_id\":\"order_abc123\"}}}}";
        String signature = sign(payload);

        when(orderRepository.findByRazorpayOrderIdForUpdate("order_abc123")).thenReturn(Optional.of(order));

        paymentService.handleRazorpayWebhook(payload, signature);

        // Silent no-op: original payment id untouched, no save, no duplicate email.
        assertThat(order.getRazorpayPaymentId()).isEqualTo("pay_original");
        verify(orderRepository, never()).save(any());
        verifyNoInteractions(emailService);
    }

    @Test
    void webhookForAnUnknownRazorpayOrderIdDoesNotThrow() throws Exception {
        String payload = "{\"event\":\"payment.captured\",\"payload\":{\"payment\":{\"entity\":{\"id\":\"pay_xyz\",\"order_id\":\"order_never_seen\"}}}}";
        String signature = sign(payload);

        when(orderRepository.findByRazorpayOrderIdForUpdate("order_never_seen")).thenReturn(Optional.empty());

        // Logs a warning internally and returns — must not surface an error back to
        // Razorpay (which would just cause pointless webhook retries).
        paymentService.handleRazorpayWebhook(payload, signature);

        verify(orderRepository, never()).save(any());
    }
}

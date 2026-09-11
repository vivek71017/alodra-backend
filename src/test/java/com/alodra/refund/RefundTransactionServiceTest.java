package com.alodra.refund;

import com.alodra.entity.Order;
import com.alodra.repository.OrderRepository;
import com.alodra.service.OrderService;
import com.alodra.enums.OrderStatus;
import com.alodra.exception.ResourceNotFoundException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.alodra.service.PaymentService;
import com.alodra.entity.Refund;
import com.alodra.repository.RefundRepository;
import com.alodra.service.RefundService;
import com.alodra.enums.RefundStatus;
import com.alodra.service.RefundTransactionService;

/**
 * Package-private class, tested from the same package deliberately rather than only via
 * RefundService — this is where the actual money-safety guarantees live (order-row
 * lock, in-flight duplicate check, amount sourced from the order, one-time restock).
 * RefundService itself is not unit-tested here: its only additional logic is the real
 * Razorpay HTTP call (RestClient's fluent chain, same "awkward to mock cleanly, needs a
 * live/sandboxed account" situation as PaymentService#createRazorpayOrder's success
 * path) plus straightforward audit-logging calls around it.
 */
@ExtendWith(MockitoExtension.class)
class RefundTransactionServiceTest {

    @Mock private OrderRepository orderRepository;
    @Mock private RefundRepository refundRepository;
    @Mock private OrderService orderService;

    @InjectMocks
    private RefundTransactionService refundTransactionService;

    private final UUID orderId = UUID.randomUUID();

    private Order paidOrder() {
        Order order = new Order();
        order.setId(orderId);
        order.setStatus(OrderStatus.PAID);
        order.setTotal(new BigDecimal("1234.56"));
        order.setRazorpayPaymentId("pay_abc123");
        return order;
    }

    @Test
    void prepareRefundRequestRejectsAnIneligibleOrderStatus() {
        Order order = paidOrder();
        order.setStatus(OrderStatus.PENDING_PAYMENT);
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(orderService.isRefundEligible(OrderStatus.PENDING_PAYMENT)).thenReturn(false);

        assertThatThrownBy(() -> refundTransactionService.prepareRefundRequest(orderId, "customer request"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not eligible");
        verify(refundRepository, never()).save(any());
    }

    @Test
    void prepareRefundRequestRejectsWhenAnotherRefundIsAlreadyInFlight() {
        Order order = paidOrder();
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(orderService.isRefundEligible(OrderStatus.PAID)).thenReturn(true);

        Refund inFlight = new Refund();
        inFlight.setId(UUID.randomUUID());
        when(refundRepository.findFirstByOrderIdAndStatusIn(eq(orderId), any()))
                .thenReturn(Optional.of(inFlight));

        // This is the actual duplicate-refund guard this test suite most needs to prove
        // "MUST fail" for: two refund attempts for the same order must never both
        // proceed to calling Razorpay.
        assertThatThrownBy(() -> refundTransactionService.prepareRefundRequest(orderId, "customer request"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already in progress");
        verify(refundRepository, never()).save(any());
    }

    @Test
    void prepareRefundRequestRejectsWhenNoPaymentIdIsOnRecord() {
        Order order = paidOrder();
        order.setRazorpayPaymentId(null);
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(orderService.isRefundEligible(OrderStatus.PAID)).thenReturn(true);
        when(refundRepository.findFirstByOrderIdAndStatusIn(eq(orderId), any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> refundTransactionService.prepareRefundRequest(orderId, "customer request"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("No Razorpay payment reference");
    }

    @Test
    void prepareRefundRequestSourcesTheAmountFromTheOrderNeverFromTheCaller() {
        // The reason/amount protocol on this method takes NO amount parameter at all —
        // this test proves that at the type level as much as at runtime: the refund
        // amount saved is always order.getTotal(), there is no client-supplied number
        // anywhere in this path for an attacker to manipulate.
        Order order = paidOrder();
        order.setTotal(new BigDecimal("999.99"));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(orderService.isRefundEligible(OrderStatus.PAID)).thenReturn(true);
        when(refundRepository.findFirstByOrderIdAndStatusIn(eq(orderId), any())).thenReturn(Optional.empty());
        when(refundRepository.save(any(Refund.class))).thenAnswer(inv -> inv.getArgument(0));

        Refund result = refundTransactionService.prepareRefundRequest(orderId, "customer request");

        assertThat(result.getAmount()).isEqualByComparingTo("999.99");
        assertThat(result.getStatus()).isEqualTo(RefundStatus.REQUESTED);
        assertThat(result.getRazorpayPaymentId()).isEqualTo("pay_abc123");
    }

    @Test
    void prepareRefundRequestRejectsAnUnknownOrder() {
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> refundTransactionService.prepareRefundRequest(orderId, "reason"))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void resolveOutcomeToSucceededTriggersOrderServiceMarkRefundedExactlyOnce() {
        Refund refund = new Refund();
        refund.setId(UUID.randomUUID());
        refund.setOrderId(orderId);
        refund.setStatus(RefundStatus.REQUESTED);
        when(refundRepository.findById(refund.getId())).thenReturn(Optional.of(refund));
        when(refundRepository.save(any(Refund.class))).thenAnswer(inv -> inv.getArgument(0));

        refundTransactionService.resolveOutcome(refund.getId(), "rfnd_abc", RefundStatus.SUCCEEDED, null);

        verify(orderService).markRefunded(orderId);
    }

    @Test
    void resolveOutcomeToProcessingDoesNotTouchOrderState() {
        // This is the "stock restoration must not happen twice / must not happen early"
        // guard from the order side: markRefunded (which is what actually restocks) is
        // ONLY called for a confirmed SUCCEEDED outcome, never for an intermediate or
        // failed one.
        Refund refund = new Refund();
        refund.setId(UUID.randomUUID());
        refund.setOrderId(orderId);
        refund.setStatus(RefundStatus.REQUESTED);
        when(refundRepository.findById(refund.getId())).thenReturn(Optional.of(refund));
        when(refundRepository.save(any(Refund.class))).thenAnswer(inv -> inv.getArgument(0));

        refundTransactionService.resolveOutcome(refund.getId(), null, RefundStatus.PROCESSING, null);

        verify(orderService, never()).markRefunded(any());
    }

    @Test
    void resolveOutcomeToFailedDoesNotTouchOrderState() {
        Refund refund = new Refund();
        refund.setId(UUID.randomUUID());
        refund.setOrderId(orderId);
        refund.setStatus(RefundStatus.REQUESTED);
        when(refundRepository.findById(refund.getId())).thenReturn(Optional.of(refund));
        when(refundRepository.save(any(Refund.class))).thenAnswer(inv -> inv.getArgument(0));

        Refund result = refundTransactionService.resolveOutcome(refund.getId(), null, RefundStatus.FAILED, "Razorpay declined");

        assertThat(result.getStatus()).isEqualTo(RefundStatus.FAILED);
        assertThat(result.getFailureReason()).isEqualTo("Razorpay declined");
        verify(orderService, never()).markRefunded(any());
    }

    @Test
    void resolveOutcomeRejectsAVanishedRefundRecord() {
        UUID missingId = UUID.randomUUID();
        when(refundRepository.findById(missingId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> refundTransactionService.resolveOutcome(missingId, "rfnd_x", RefundStatus.SUCCEEDED, null))
                .isInstanceOf(IllegalStateException.class);
        verify(orderService, never()).markRefunded(any());
    }
}

package com.alodra.service;

import com.alodra.exception.ResourceNotFoundException;
import com.alodra.entity.Order;
import com.alodra.repository.OrderRepository;
import com.alodra.enums.OrderStatus;
import com.alodra.entity.Refund;
import com.alodra.dto.RefundDto;
import com.alodra.repository.RefundRepository;
import com.alodra.enums.RefundStatus;
import com.alodra.entity.User;
import com.alodra.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import com.alodra.dto.PaymentDto;

/**
 * Read-oriented admin view over the same Order + Refund data Phase 3/4 already built —
 * no new payment concept, no second refund system. The one actual refund ACTION
 * (POST /admin/orders/{id}/refund, RefundService) is untouched and unduplicated; this
 * class only reads.
 */
@Service
@RequiredArgsConstructor
public class PaymentAdminService {

    private final OrderRepository orderRepository;
    private final UserRepository userRepository;
    private final RefundRepository refundRepository;

    /**
     * Same batch-resolution discipline as OrderService#searchForAdmin: one query for
     * the page of orders, one batch query for customers, one batch query for refunds —
     * never a per-row lookup regardless of page size.
     */
    @Transactional(readOnly = true)
    public Page<PaymentDto.AdminListItem> search(String query, OrderStatus orderStatus, RefundStatus refundStatus,
                                                   boolean unrefundedOnly, Instant from, Instant to, Pageable pageable) {
        String normalizedQuery = (query == null || query.isBlank()) ? "" : query.trim();
        Page<Order> page = orderRepository.searchPayments(normalizedQuery, orderStatus, refundStatus, unrefundedOnly, from, to, pageable);

        List<UUID> orderIds = page.getContent().stream().map(Order::getId).toList();

        List<UUID> userIds = page.getContent().stream().map(Order::getUserId).distinct().toList();
        Map<UUID, User> usersById = userIds.isEmpty() ? Map.of() : userRepository.findAllById(userIds).stream()
                .collect(Collectors.toMap(User::getId, u -> u));

        // Reduced to "most recent refund per order" — an order can have more than one
        // Refund row (e.g. a FAILED attempt followed by a later successful retry, see
        // RefundTransactionService), and the list view shows the current/latest state,
        // not the full history (that's what the detail view is for).
        Map<UUID, Refund> latestRefundByOrder = orderIds.isEmpty() ? Map.of() : refundRepository.findByOrderIdIn(orderIds).stream()
                .collect(Collectors.toMap(Refund::getOrderId, r -> r,
                        (a, b) -> a.getCreatedAt().isAfter(b.getCreatedAt()) ? a : b));

        return page.map(order -> {
            User customer = usersById.get(order.getUserId());
            Refund latestRefund = latestRefundByOrder.get(order.getId());
            return new PaymentDto.AdminListItem(
                    order.getId(), order.getUserId(),
                    customer != null ? customer.getEmail() : null,
                    customer != null ? customer.getPhone() : null,
                    order.getRazorpayOrderId(), order.getRazorpayPaymentId(), order.getTotal(),
                    order.getStatus(), latestRefund != null ? latestRefund.getStatus() : null,
                    order.getCreatedAt(), order.getUpdatedAt()
            );
        });
    }

    @Transactional(readOnly = true)
    public PaymentDto.AdminDetailResponse detail(UUID orderId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + orderId));
        User customer = userRepository.findById(order.getUserId()).orElse(null);
        List<RefundDto.Response> refunds = refundRepository.findByOrderIdOrderByCreatedAtDesc(orderId).stream()
                .map(RefundDto.Response::from)
                .toList();

        return new PaymentDto.AdminDetailResponse(
                order.getId(), order.getUserId(),
                customer != null ? customer.getEmail() : null,
                customer != null ? customer.getPhone() : null,
                order.getRazorpayOrderId(), order.getRazorpayPaymentId(), order.getTotal(),
                order.getStatus(), refunds, order.getCreatedAt(), order.getUpdatedAt()
        );
    }
}

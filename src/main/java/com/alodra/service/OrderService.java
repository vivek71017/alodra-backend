package com.alodra.service;

import com.alodra.enums.AuditAction;
import com.alodra.service.AuditLogService;
import com.alodra.enums.AuditTargetType;
import com.alodra.entity.Cart;
import com.alodra.repository.CartRepository;
import com.alodra.entity.Coupon;
import com.alodra.service.CouponService;
import com.alodra.exception.ResourceNotFoundException;
import com.alodra.service.SmsNotificationService;
import com.alodra.entity.Product;
import com.alodra.repository.ProductRepository;
import com.alodra.service.SettingsService;
import com.alodra.entity.User;
import com.alodra.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import com.alodra.controller.DashboardController;
import com.alodra.entity.Order;
import com.alodra.dto.OrderDto;
import com.alodra.entity.OrderItem;
import com.alodra.repository.OrderRepository;
import com.alodra.enums.OrderStatus;
import com.alodra.entity.Refund;

@Service
@RequiredArgsConstructor
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    private final OrderRepository orderRepository;
    private final CartRepository cartRepository;
    private final ProductRepository productRepository;
    private final UserRepository userRepository;
    private final CouponService couponService;
    private final SettingsService settingsService;
    private final SmsNotificationService smsNotificationService;
    private final AuditLogService auditLogService;

    /** How long an order can sit unpaid before the cleanup job cancels it and restocks. */
    private static final long ABANDONED_ORDER_TIMEOUT_MINUTES = 30;

    /**
     * Valid forward transitions for the GENERIC admin status-change endpoint only.
     * Anything not listed here (including all transitions out of a terminal state like
     * DELIVERED/CANCELLED/REFUNDED) is rejected — this used to be fully permissive,
     * which let an admin accidentally move a DELIVERED order back to PENDING_PAYMENT
     * with no trace of why.
     *
     * Phase 4 removed two entries that used to be here, both for the same reason —
     * this generic endpoint must never be a backdoor around a trusted verification path:
     *
     *   - PENDING_PAYMENT -> PAID: this application has no legitimate offline/manual
     *     payment workflow (confirmed by inspection — no payment-method selector
     *     anywhere in checkout, no COD/bank-transfer code path exists at all). The
     *     ONLY trusted way an order becomes PAID is PaymentService's Razorpay-webhook
     *     handler (signature-verified, idempotent) — see markOrderPaidAndNotify, which
     *     sets the status directly and does NOT go through this method or this map at
     *     all, so removing this entry has zero effect on real payment confirmation.
     *
     *   - {PAID,PROCESSING,SHIPPED,DELIVERED} -> REFUNDED: "REFUNDED" must only ever be
     *     reached after an actual, confirmed Razorpay refund — see markRefunded below
     *     and RefundService, which is now the ONLY code path that can set this status.
     *     REFUND_ELIGIBLE_STATUSES (below) captures the same four source states for
     *     that dedicated path's own eligibility check — kept as a separate constant,
     *     deliberately not reintroduced into this map.
     *
     * Later hardening removed a THIRD dangerous entry: {PAID,PROCESSING} -> CANCELLED.
     * This used to be allowed, and updateStatus() below would restock() the order and
     * mark it CANCELLED with no refund ever happening — the customer's payment simply
     * vanished from the order's perspective while Razorpay still held their money.
     * Cancelling a paid order must always go through RefundService (the "Refund order"
     * admin action), which actually reverses the charge via Razorpay before restocking
     * — restocking on a genuine refund happens in markRefunded below, only after
     * Razorpay confirms the refund succeeded. An order that hasn't been paid yet
     * (PENDING_PAYMENT) has no charge to reverse, so PENDING_PAYMENT -> CANCELLED
     * remains the one legitimate "cancel" transition through this generic endpoint.
     */
    private static final Map<OrderStatus, EnumSet<OrderStatus>> ALLOWED_TRANSITIONS = buildTransitions();

    /**
     * The only states a refund can be initiated from — used exclusively by
     * RefundService's eligibility check, never by the generic updateStatus path above.
     * Intentionally the same four states that used to feed into ALLOWED_TRANSITIONS'
     * REFUNDED entries, before Phase 4 split "can this order be refunded at all" from
     * "can the generic endpoint set REFUNDED directly" (the answer to the second
     * question is now always no).
     */
    private static final EnumSet<OrderStatus> REFUND_ELIGIBLE_STATUSES =
            EnumSet.of(OrderStatus.PAID, OrderStatus.PROCESSING, OrderStatus.SHIPPED, OrderStatus.DELIVERED);

    /** Used by RefundService's own eligibility check before it locks the order or calls
     *  Razorpay at all — kept as a method rather than exposing the EnumSet itself. */
    public boolean isRefundEligible(OrderStatus status) {
        return REFUND_ELIGIBLE_STATUSES.contains(status);
    }

    private static Map<OrderStatus, EnumSet<OrderStatus>> buildTransitions() {
        Map<OrderStatus, EnumSet<OrderStatus>> map = new EnumMap<>(OrderStatus.class);
        map.put(OrderStatus.PENDING_PAYMENT, EnumSet.of(OrderStatus.CANCELLED));
        // No -> CANCELLED here: a PAID order has real money behind it. Cancelling it
        // must go through RefundService, never this generic endpoint. See
        // ALLOWED_TRANSITIONS' javadoc above for the full reasoning.
        map.put(OrderStatus.PAID, EnumSet.of(OrderStatus.PROCESSING));
        map.put(OrderStatus.PROCESSING, EnumSet.of(OrderStatus.SHIPPED));
        map.put(OrderStatus.SHIPPED, EnumSet.of(OrderStatus.DELIVERED));
        map.put(OrderStatus.DELIVERED, EnumSet.noneOf(OrderStatus.class));
        map.put(OrderStatus.CANCELLED, EnumSet.noneOf(OrderStatus.class));
        map.put(OrderStatus.REFUNDED, EnumSet.noneOf(OrderStatus.class));
        return map;
    }

    /**
     * Converts the caller's cart into an order. Stock and price are both re-verified
     * against the live Product row rather than trusting the cart's snapshot — a cart
     * can sit for hours or days, and neither stock nor price should be stale at the
     * moment money is actually about to move.
     *
     * Stock is deducted at order-creation time, not at payment time, to prevent a race
     * where two people "pay" for the last unit. If payment never completes, the scheduled
     * {@link #cancelAbandonedOrders()} job below cancels the order and restocks it.
     */
    @Transactional
    public OrderDto.Response checkout(UUID userId, OrderDto.CheckoutRequest request) {
        Cart cart = cartRepository.findByOwnerId(userId)
                .orElseThrow(() -> new IllegalArgumentException("Your cart is empty"));
        if (cart.getItems().isEmpty()) {
            throw new IllegalArgumentException("Your cart is empty");
        }

        Order order = new Order();
        order.setUserId(userId);
        order.setStatus(OrderStatus.PENDING_PAYMENT);
        order.setShippingAddress(request.shippingAddress().toEntity());

        BigDecimal subtotal = BigDecimal.ZERO;

        // Locked in a stable order (by product id) across all items in this checkout
        // so two concurrent multi-item checkouts that share products can't deadlock
        // each other by acquiring row locks in opposite orders.
        var itemsByProductId = cart.getItems().stream()
                .sorted((a, b) -> a.getProductId().compareTo(b.getProductId()))
                .toList();

        for (var cartItem : itemsByProductId) {
            // Pessimistic write lock: held until this transaction commits/rolls back,
            // so a concurrent checkout for the same product blocks here and then sees
            // the post-decrement stock — the read-check-write below is now atomic
            // instead of racing (audit High-1).
            Product product = productRepository.findByIdForUpdate(cartItem.getProductId())
                    .filter(Product::isActive)
                    .orElseThrow(() -> new ResourceNotFoundException(
                            "A product in your cart is no longer available: " + cartItem.getProductId()));

            if (product.getStockQuantity() < cartItem.getQuantity()) {
                throw new IllegalArgumentException(
                        "Only " + product.getStockQuantity() + " unit(s) of '" + product.getName()
                                + "' left in stock — please update your cart");
            }

            // Re-priced at checkout time, deliberately not the cart's older snapshot.
            OrderItem orderItem = new OrderItem(product.getId(), product.getName(), product.getPrice(), cartItem.getQuantity());
            order.addItem(orderItem);
            subtotal = subtotal.add(orderItem.lineTotal());

            product.setStockQuantity(product.getStockQuantity() - cartItem.getQuantity());
            productRepository.save(product);
        }

        order.setSubtotal(subtotal);

        BigDecimal discount = BigDecimal.ZERO;
        if (request.couponCode() != null && !request.couponCode().isBlank()) {
            // Locked read-then-increment, same reasoning as the stock decrement above:
            // without the lock, two concurrent checkouts against a maxRedemptions=1
            // coupon could both pass isValidFor() before either increments
            // timesRedeemed (audit High-1's coupon counterpart).
            Coupon coupon = couponService.validateAndRedeem(request.couponCode(), subtotal);
            discount = coupon.computeDiscount(subtotal);
            order.setCouponCode(coupon.getCode());
            order.setDiscountAmount(discount);
        } else {
            order.setDiscountAmount(BigDecimal.ZERO);
        }

        BigDecimal shippingFee = computeShippingFee(subtotal);
        order.setShippingFee(shippingFee);
        order.setTotal(subtotal.subtract(discount).add(shippingFee));

        Order saved = orderRepository.save(order);

        cart.getItems().clear();
        cartRepository.save(cart);

        return OrderDto.Response.from(saved);
    }

    /**
     * Flat-rate shipping with a free-shipping threshold, both admin-editable via
     * /api/v1/admin/settings/shipping (see SettingsService — defaults are ₹50 flat,
     * free above ₹499). Deliberately evaluated against the pre-discount subtotal, not
     * the post-coupon amount, so a large coupon can't also erode the free-shipping
     * threshold — "spend ₹499" means ₹499 of product, not ₹499 after markdown.
     */
    private BigDecimal computeShippingFee(BigDecimal subtotal) {
        Map<String, String> shipping = settingsService.getByCategory("shipping");
        BigDecimal flatRate = new BigDecimal(shipping.getOrDefault("shipping.flat_rate", "50"));
        BigDecimal freeAbove = new BigDecimal(shipping.getOrDefault("shipping.free_above", "499"));
        return subtotal.compareTo(freeAbove) >= 0 ? BigDecimal.ZERO : flatRate;
    }

    @Transactional(readOnly = true)
    public Page<OrderDto.Response> listMyOrders(UUID userId, Pageable pageable) {
        return orderRepository.findByUserId(userId, pageable).map(OrderDto.Response::from);
    }

    @Transactional(readOnly = true)
    public OrderDto.Response getMyOrder(UUID userId, UUID orderId) {
        Order order = orderRepository.findByIdAndUserId(orderId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + orderId));
        return OrderDto.Response.from(order);
    }

    /** Used by the invoice endpoint, which needs the entity (shipping address, items) rather than the DTO. */
    @Transactional(readOnly = true)
    public Order getOwnedOrderEntity(UUID userId, UUID orderId) {
        return orderRepository.findByIdAndUserId(orderId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + orderId));
    }

    /**
     * Public (no login) order lookup for the "Track Order" page — verified by matching
     * the phone number on file instead of authentication. Deliberately returns the exact
     * same error for "no such order" and "wrong phone" so this can't be used to enumerate
     * valid order ids by trying phone numbers against them.
     */
    @Transactional(readOnly = true)
    public OrderDto.TrackResponse track(OrderDto.TrackRequest request) {
        Order order = orderRepository.findById(request.orderId())
                .filter(o -> o.getShippingAddress() != null
                        && normalizePhone(o.getShippingAddress().getPhone()).equals(normalizePhone(request.phone())))
                .orElseThrow(() -> new ResourceNotFoundException("No order found with that id and phone number"));
        return OrderDto.TrackResponse.from(order);
    }

    private String normalizePhone(String phone) {
        return phone == null ? "" : phone.replaceAll("[^0-9]", "");
    }

    // ---------- admin ----------

    /**
     * Admin order search/list. Two extra queries beyond the page of orders itself —
     * one batch lookup for item counts, one batch lookup for customer email/phone —
     * regardless of page size, never one query per row. See
     * OrderRepository#countItemsByOrderIds and this method's own batch use of
     * userRepository.findAllById for why this isn't N+1.
     */
    @Transactional(readOnly = true)
    public Page<OrderDto.AdminListItem> searchForAdmin(String query, OrderStatus status, Instant from, Instant to, Pageable pageable) {
        String normalizedQuery = (query == null || query.isBlank()) ? "" : query.trim();
        Page<Order> page = orderRepository.search(normalizedQuery, status, from, to, pageable);

        List<UUID> orderIds = page.getContent().stream().map(Order::getId).toList();
        Map<UUID, Integer> itemCounts = orderIds.isEmpty() ? Map.of() : orderRepository.countItemsByOrderIds(orderIds).stream()
                .collect(Collectors.toMap(row -> (UUID) row[0], row -> ((Long) row[1]).intValue()));

        List<UUID> userIds = page.getContent().stream().map(Order::getUserId).distinct().toList();
        Map<UUID, User> usersById = userIds.isEmpty() ? Map.of() : userRepository.findAllById(userIds).stream()
                .collect(Collectors.toMap(User::getId, u -> u));

        return page.map(order -> {
            User customer = usersById.get(order.getUserId());
            return OrderDto.AdminListItem.from(order,
                    customer != null ? customer.getEmail() : null,
                    customer != null ? customer.getPhone() : null,
                    itemCounts.getOrDefault(order.getId(), 0));
        });
    }

    @Transactional(readOnly = true)
    public OrderDto.AdminDetailResponse getAdminOrderDetail(UUID orderId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + orderId));
        User customer = userRepository.findById(order.getUserId()).orElse(null);
        return OrderDto.AdminDetailResponse.from(order,
                customer != null ? customer.getEmail() : null,
                customer != null ? customer.getPhone() : null);
    }

    @Transactional
    public OrderDto.Response updateStatus(UUID orderId, OrderStatus newStatus) {
        return updateStatus(orderId, newStatus, null);
    }

    @Transactional
    public OrderDto.Response updateStatus(UUID orderId, OrderStatus newStatus, UUID adminUserId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + orderId));

        if (order.getStatus() == newStatus) {
            return OrderDto.Response.from(order); // no-op, not an error
        }

        OrderStatus previousStatus = order.getStatus();
        EnumSet<OrderStatus> allowed = ALLOWED_TRANSITIONS.get(previousStatus);
        if (allowed == null || !allowed.contains(newStatus)) {
            throw new IllegalArgumentException(
                    "Cannot move an order from " + previousStatus + " to " + newStatus);
        }

        // REFUNDED is deliberately absent here now — it can no longer reach this method
        // at all (removed from ALLOWED_TRANSITIONS above), so CANCELLED is the only
        // remaining case. See markRefunded below for how an order actually becomes
        // REFUNDED, and why restocking there is a completely separate, one-time call.
        if (newStatus == OrderStatus.CANCELLED) {
            restock(order);
        }

        order.setStatus(newStatus);
        Order saved = orderRepository.save(order);

        if (newStatus == OrderStatus.SHIPPED || newStatus == OrderStatus.DELIVERED) {
            smsNotificationService.sendOrderStatusUpdate(
                    order.getShippingAddress().getPhone(), order.getId().toString().substring(0, 8), newStatus.name());
        }

        if (adminUserId != null) {
            auditLogService.log(adminUserId, AuditAction.ORDER_STATUS_CHANGED, AuditTargetType.ORDER,
                    orderId.toString(),
                    Map.of("status", previousStatus.name()), Map.of("status", newStatus.name()));
        }

        return OrderDto.Response.from(saved);
    }

    /**
     * The ONLY method in this codebase that can set an order's status to REFUNDED.
     * Called exclusively by RefundService, exclusively after Razorpay has confirmed the
     * refund actually succeeded — never speculatively, never before that confirmation.
     * Re-asserts REFUND_ELIGIBLE_STATUSES itself (rather than trusting the caller
     * already checked) so this method can never be misused to fake a refund on an
     * order in the wrong state, even by a future caller that forgets to re-derive the
     * check.
     *
     * Restocking here happens exactly once per call — what actually prevents this
     * method being invoked twice for the same order is RefundService's own guard
     * (locking the order row and checking for an existing non-FAILED Refund record
     * before it ever calls Razorpay in the first place, all in one short transaction —
     * see RefundService for the full reasoning). This method does not re-derive that
     * protection itself; it trusts RefundService already established it's safe to call.
     */
    @Transactional
    public void markRefunded(UUID orderId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + orderId));
        if (!REFUND_ELIGIBLE_STATUSES.contains(order.getStatus())) {
            throw new IllegalStateException(
                    "Order " + orderId + " is not in a refund-eligible status (currently " + order.getStatus() + ")");
        }
        restock(order);
        order.setStatus(OrderStatus.REFUNDED);
        orderRepository.save(order);
    }

    /**
     * Pre-Phase-6 4-metric summary. Kept for backward compatibility (nothing currently
     * calls this from the frontend as of Phase 6 — AdminDashboardPage now uses
     * DashboardController's /api/v1/admin/dashboard instead — but the endpoint itself
     * is left in place rather than deleted, in case something else still points at it).
     *
     * Phase 6 fix: totalRevenue previously summed orders.subtotal, which ignores
     * shippingFee and discountAmount — understating revenue on any order with shipping
     * and overstating it relative to what a discounted order actually collected. This
     * now sums orders.total (what was actually charged), using the SAME status set as
     * DashboardService.REVENUE_STATUSES (PAID, PROCESSING, SHIPPED, DELIVERED, and now
     * also REFUNDED, which wasn't included before either) — see that class's javadoc
     * for the full revenue definition. There is now exactly one revenue definition in
     * this codebase, not two contradictory ones.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> adminStats() {
        long totalOrders = orderRepository.count();
        long pendingPayment = orderRepository.countByStatus(OrderStatus.PENDING_PAYMENT);
        BigDecimal totalRevenue = orderRepository.sumTotalByStatusIn(
                List.of(OrderStatus.PAID, OrderStatus.PROCESSING, OrderStatus.SHIPPED,
                        OrderStatus.DELIVERED, OrderStatus.REFUNDED));
        long totalProducts = productRepository.count();
        return Map.of(
                "totalOrders", totalOrders,
                "pendingPayment", pendingPayment,
                "totalRevenue", totalRevenue != null ? totalRevenue : BigDecimal.ZERO,
                "totalProducts", totalProducts
        );
    }

    /**
     * Runs every 5 minutes. Cancels any order still PENDING_PAYMENT after
     * {@link #ABANDONED_ORDER_TIMEOUT_MINUTES} and restocks its items — otherwise stock
     * deducted at checkout for an abandoned cart would be held hostage forever.
     *
     * Production-readiness hardening: this used to fetch the whole candidate list
     * (Order entities, unlocked) once and blindly cancel+restock every one of them.
     * That raced against PaymentService#handleRazorpayWebhook: if a webhook for one of
     * these orders committed PAID in between this method's initial read and its later
     * write, this method's blind UPDATE (no row lock, no re-check) would silently
     * overwrite PAID back to CANCELLED — and overwrite razorpayPaymentId back to null
     * with it, since a plain JPA save() writes every mapped column, not just the ones
     * this method touched. The result: Razorpay actually holds the customer's money,
     * the order shows CANCELLED, stock was incorrectly restored, and nothing anywhere
     * flags the order for a refund. Now: only ids are fetched unlocked up front (see
     * findIdsByStatusAndCreatedAtBefore); each order is then individually locked via
     * findByIdForUpdate (same pessimistic-write pattern PaymentService's webhook
     * handler now also uses via findByRazorpayOrderIdForUpdate) and its status
     * re-verified under that lock immediately before acting. Whichever of the two
     * transactions — this one or the webhook's — gets to a given order's row first
     * wins; the other blocks until the first commits, then sees the now-current status
     * and skips a no-longer-PENDING_PAYMENT order rather than overwriting it.
     */
    @Scheduled(fixedDelay = 5 * 60 * 1000)
    @Transactional
    public void cancelAbandonedOrders() {
        Instant cutoff = Instant.now().minus(ABANDONED_ORDER_TIMEOUT_MINUTES, ChronoUnit.MINUTES);
        List<UUID> candidateIds = orderRepository.findIdsByStatusAndCreatedAtBefore(OrderStatus.PENDING_PAYMENT, cutoff);
        for (UUID orderId : candidateIds) {
            orderRepository.findByIdForUpdate(orderId).ifPresent(order -> {
                // Re-check under the lock — a webhook may have paid this exact order
                // in the window between the unlocked id lookup above and this method
                // acquiring the row lock. If so, this is not an error: the payment
                // legitimately won the race, so this order is simply no longer this
                // cleanup job's concern.
                if (order.getStatus() != OrderStatus.PENDING_PAYMENT) {
                    log.info("Skipping abandoned-order cleanup for order {} — status is now {}, not PENDING_PAYMENT "
                            + "(a payment webhook likely arrived first)", orderId, order.getStatus());
                    return;
                }
                restock(order);
                order.setStatus(OrderStatus.CANCELLED);
                orderRepository.save(order);
                log.info("Cancelled and restocked abandoned order {} (created {})", order.getId(), order.getCreatedAt());
            });
        }
    }

    private void restock(Order order) {
        for (OrderItem item : order.getItems()) {
            productRepository.findById(item.getProductId()).ifPresent(product -> {
                product.setStockQuantity(product.getStockQuantity() + item.getQuantity());
                productRepository.save(product);
            });
        }
    }
}


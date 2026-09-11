package com.alodra.order;

import com.alodra.entity.Cart;
import com.alodra.entity.CartItem;
import com.alodra.repository.CartRepository;
import com.alodra.entity.Coupon;
import com.alodra.service.CouponService;
import com.alodra.enums.DiscountType;
import com.alodra.entity.Product;
import com.alodra.entity.Category;
import com.alodra.repository.ProductRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.alodra.entity.Order;
import com.alodra.controller.OrderController;
import com.alodra.dto.OrderDto;
import com.alodra.entity.OrderItem;
import com.alodra.repository.OrderRepository;
import com.alodra.service.OrderService;
import com.alodra.enums.OrderStatus;
import com.alodra.service.RefundService;
import com.alodra.exception.ResourceNotFoundException;
import com.alodra.service.SettingsService;
import com.alodra.entity.ShippingAddress;

@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    @Mock private OrderRepository orderRepository;
    @Mock private CartRepository cartRepository;
    @Mock private ProductRepository productRepository;
    @Mock private CouponService couponService;
    @Mock private com.alodra.service.SettingsService settingsService;

    @InjectMocks
    private OrderService orderService;

    private final UUID userId = UUID.randomUUID();

    private ShippingAddress.Request address() {
        return new ShippingAddress.Request(
                "Jane Doe", "9999999999", "221B Baker St", null, "Mumbai", "MH", "400001", "IN");
    }

    /** Order/OrderItem never actually read anything off Category — these tests only need
     *  Product.builder().category(...) to receive a non-null, valid entity. */
    private Category testCategory() {
        Category category = new Category();
        category.setId(UUID.randomUUID());
        category.setSlug("test-category");
        category.setName("Test Category");
        return category;
    }

    /** Matches SettingsService's real defaults — flat ₹50, free above ₹499. */
    private java.util.Map<String, String> shippingDefaults() {
        return java.util.Map.of("shipping.flat_rate", "50", "shipping.free_above", "499");
    }

    @Test
    void checkoutRejectsWhenCartIsEmpty() {
        Cart emptyCart = new Cart();
        when(cartRepository.findByOwnerId(userId)).thenReturn(Optional.of(emptyCart));

        assertThatThrownBy(() -> orderService.checkout(userId, new OrderDto.CheckoutRequest(address(), null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("empty");
    }

    @Test
    void checkoutDeductsStockAndComputesSubtotalAtCurrentPrice() {
        UUID productId = UUID.randomUUID();
        Product product = Product.builder()
                .id(productId).slug("niacinamide-lotion").name("Niacinamide Lotion")
                .category(testCategory()).price(new BigDecimal("549.00"))
                .stockQuantity(10).active(true).build();

        Cart cart = new Cart();
        cart.addItem(new CartItem(productId, 3, new BigDecimal("500.00"))); // stale cart-snapshot price

        when(cartRepository.findByOwnerId(userId)).thenReturn(Optional.of(cart));
        when(productRepository.findByIdForUpdate(productId)).thenReturn(Optional.of(product));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
        when(settingsService.getByCategory("shipping")).thenReturn(shippingDefaults());

        OrderDto.Response response = orderService.checkout(userId, new OrderDto.CheckoutRequest(address(), null));

        // Priced at the CURRENT product price (549), not the stale cart snapshot (500).
        assertThat(response.subtotal()).isEqualByComparingTo("1647.00");
        assertThat(response.shippingFee()).isEqualByComparingTo("0.00"); // over the free-shipping threshold
        assertThat(response.total()).isEqualByComparingTo("1647.00"); // no coupon applied
        assertThat(product.getStockQuantity()).isEqualTo(7);
        assertThat(cart.getItems()).isEmpty(); // cart cleared after checkout
    }

    @Test
    void checkoutChargesFlatShippingWhenBelowTheFreeThreshold() {
        UUID productId = UUID.randomUUID();
        Product product = Product.builder()
                .id(productId).slug("salicylic-facewash").name("Salicylic Facewash")
                .category(testCategory()).price(new BigDecimal("449.00"))
                .stockQuantity(10).active(true).build();

        Cart cart = new Cart();
        cart.addItem(new CartItem(productId, 1, new BigDecimal("449.00"))); // subtotal 449 < 499 threshold

        when(cartRepository.findByOwnerId(userId)).thenReturn(Optional.of(cart));
        when(productRepository.findByIdForUpdate(productId)).thenReturn(Optional.of(product));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
        when(settingsService.getByCategory("shipping")).thenReturn(shippingDefaults());

        OrderDto.Response response = orderService.checkout(userId, new OrderDto.CheckoutRequest(address(), null));

        assertThat(response.shippingFee()).isEqualByComparingTo("50.00");
        assertThat(response.total()).isEqualByComparingTo("499.00"); // 449 + 50 shipping
    }

    @Test
    void checkoutRejectsWhenStockIsInsufficient() {
        UUID productId = UUID.randomUUID();
        Product product = Product.builder()
                .id(productId).slug("zinc-sunscreen").name("Zinc Sunscreen")
                .category(testCategory()).price(new BigDecimal("599.00"))
                .stockQuantity(2).active(true).build();

        Cart cart = new Cart();
        cart.addItem(new CartItem(productId, 5, new BigDecimal("599.00")));

        when(cartRepository.findByOwnerId(userId)).thenReturn(Optional.of(cart));
        when(productRepository.findByIdForUpdate(productId)).thenReturn(Optional.of(product));

        assertThatThrownBy(() -> orderService.checkout(userId, new OrderDto.CheckoutRequest(address(), null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("left in stock");
    }

    @Test
    void checkoutAppliesAValidCouponToReduceTheTotal() {
        UUID productId = UUID.randomUUID();
        Product product = Product.builder()
                .id(productId).slug("niacinamide-lotion").name("Niacinamide Lotion")
                .category(testCategory()).price(new BigDecimal("500.00"))
                .stockQuantity(10).active(true).build();

        Cart cart = new Cart();
        cart.addItem(new CartItem(productId, 2, new BigDecimal("500.00"))); // subtotal = 1000.00

        Coupon coupon = new Coupon();
        coupon.setCode("SAVE10");
        coupon.setDiscountType(DiscountType.PERCENTAGE);
        coupon.setDiscountValue(new BigDecimal("10"));

        when(cartRepository.findByOwnerId(userId)).thenReturn(Optional.of(cart));
        when(productRepository.findByIdForUpdate(productId)).thenReturn(Optional.of(product));
        when(couponService.validateAndRedeem("SAVE10", new BigDecimal("1000.00"))).thenReturn(coupon);
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
        when(settingsService.getByCategory("shipping")).thenReturn(shippingDefaults());

        OrderDto.Response response = orderService.checkout(userId, new OrderDto.CheckoutRequest(address(), "SAVE10"));

        assertThat(response.subtotal()).isEqualByComparingTo("1000.00");
        assertThat(response.discountAmount()).isEqualByComparingTo("100.00");
        assertThat(response.total()).isEqualByComparingTo("900.00");
        assertThat(response.couponCode()).isEqualTo("SAVE10");
    }

    @Test
    void updateStatusRejectsAnInvalidTransition() {
        Order order = new Order();
        order.setId(UUID.randomUUID());
        order.setStatus(OrderStatus.DELIVERED);
        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));

        assertThatThrownBy(() -> orderService.updateStatus(order.getId(), OrderStatus.PENDING_PAYMENT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Cannot move");
    }

    @Test
    void updateStatusAllowsAValidForwardTransition() {
        Order order = new Order();
        order.setId(UUID.randomUUID());
        order.setStatus(OrderStatus.PAID);
        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

        OrderDto.Response result = orderService.updateStatus(order.getId(), OrderStatus.PROCESSING);

        assertThat(result.status()).isEqualTo(OrderStatus.PROCESSING);
    }

    @Test
    void cancellingAnUnpaidOrderRestocksItsItems() {
        UUID productId = UUID.randomUUID();
        Product product = Product.builder()
                .id(productId).slug("ceramide-moisturizer").name("Ceramide Moisturizer")
                .category(testCategory()).price(new BigDecimal("799.00"))
                .stockQuantity(5).active(true).build();

        Order order = new Order();
        order.setId(UUID.randomUUID());
        order.setStatus(OrderStatus.PENDING_PAYMENT); // never paid — nothing to refund
        order.addItem(new OrderItem(productId, "Ceramide Moisturizer", new BigDecimal("799.00"), 3));

        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        when(productRepository.findById(productId)).thenReturn(Optional.of(product));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

        orderService.updateStatus(order.getId(), OrderStatus.CANCELLED);

        assertThat(product.getStockQuantity()).isEqualTo(8); // 5 + 3 restocked
    }

    // --- Priority 1 regression: a PAID order must never be cancellable through the
    // generic status endpoint — that path restocks with no refund, silently losing the
    // customer's payment. Cancelling a paid order must go through RefundService instead. ---

    @Test
    void updateStatusRejectsCancellingAPaidOrderThroughTheGenericEndpoint() {
        Order order = new Order();
        order.setId(UUID.randomUUID());
        order.setStatus(OrderStatus.PAID);
        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));

        assertThatThrownBy(() -> orderService.updateStatus(order.getId(), OrderStatus.CANCELLED))
                .isInstanceOf(IllegalArgumentException.class);
        org.mockito.Mockito.verify(orderRepository, org.mockito.Mockito.never()).save(any(Order.class));
    }

    @Test
    void updateStatusRejectsCancellingAProcessingOrderThroughTheGenericEndpoint() {
        Order order = new Order();
        order.setId(UUID.randomUUID());
        order.setStatus(OrderStatus.PROCESSING);
        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));

        assertThatThrownBy(() -> orderService.updateStatus(order.getId(), OrderStatus.CANCELLED))
                .isInstanceOf(IllegalArgumentException.class);
        org.mockito.Mockito.verify(orderRepository, org.mockito.Mockito.never()).save(any(Order.class));
    }

    @Test
    void updateStatusStillAllowsCancellingAnUnpaidOrder() {
        Order order = new Order();
        order.setId(UUID.randomUUID());
        order.setStatus(OrderStatus.PENDING_PAYMENT);
        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

        OrderDto.Response result = orderService.updateStatus(order.getId(), OrderStatus.CANCELLED);

        assertThat(result.status()).isEqualTo(OrderStatus.CANCELLED);
    }

    @Test
    void abandonedOrderCleanupCancelsAndRestocksOldPendingOrders() {
        UUID productId = UUID.randomUUID();
        Product product = Product.builder()
                .id(productId).slug("oil-free-gel-moisturizer").name("Oil-Free Gel Moisturizer")
                .category(testCategory()).price(new BigDecimal("549.00"))
                .stockQuantity(10).active(true).build();

        Order stale = new Order();
        stale.setId(UUID.randomUUID());
        stale.setStatus(OrderStatus.PENDING_PAYMENT);
        stale.addItem(new OrderItem(productId, "Oil-Free Gel Moisturizer", new BigDecimal("549.00"), 2));

        when(orderRepository.findIdsByStatusAndCreatedAtBefore(org.mockito.ArgumentMatchers.eq(OrderStatus.PENDING_PAYMENT), any()))
                .thenReturn(java.util.List.of(stale.getId()));
        when(orderRepository.findByIdForUpdate(stale.getId())).thenReturn(Optional.of(stale));
        when(productRepository.findById(productId)).thenReturn(Optional.of(product));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

        orderService.cancelAbandonedOrders();

        assertThat(stale.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(product.getStockQuantity()).isEqualTo(12); // 10 + 2 restocked
    }

    // --- Priority 2 regression: the webhook-vs-cleanup race. cancelAbandonedOrders must
    // re-verify each order's status UNDER THE ROW LOCK immediately before acting — never
    // trust the unlocked candidate-id list alone, since a webhook could have paid the
    // order in the window between building that list and locking this specific row. ---

    @Test
    void abandonedOrderCleanupSkipsAnOrderThatWasPaidBetweenTheCandidateScanAndTheLock() {
        UUID productId = UUID.randomUUID();
        Product product = Product.builder()
                .id(productId).slug("zinc-matte-sunscreen").name("Zinc Matte Sunscreen")
                .category(testCategory()).price(new BigDecimal("599.00"))
                .stockQuantity(10).active(true).build();

        UUID orderId = UUID.randomUUID();
        Order raced = new Order();
        raced.setId(orderId);
        // By the time findByIdForUpdate actually locks and re-reads this row, a webhook
        // has already committed PAID — simulated here by the locked fetch simply
        // returning an order whose status no longer matches what the earlier,
        // unlocked candidate-id scan implied.
        raced.setStatus(OrderStatus.PAID);
        raced.addItem(new OrderItem(productId, "Zinc Matte Sunscreen", new BigDecimal("599.00"), 1));

        when(orderRepository.findIdsByStatusAndCreatedAtBefore(org.mockito.ArgumentMatchers.eq(OrderStatus.PENDING_PAYMENT), any()))
                .thenReturn(java.util.List.of(orderId));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(raced));

        orderService.cancelAbandonedOrders();

        // Must NOT have been touched: no restock, no save, no status change — the
        // payment legitimately won the race.
        assertThat(raced.getStatus()).isEqualTo(OrderStatus.PAID);
        verify(orderRepository, org.mockito.Mockito.never()).save(any(Order.class));
        verifyNoInteractions(productRepository);
    }

    @Test
    void abandonedOrderCleanupLocksEachOrderIndividuallyBeforeActingOnIt() {
        // Pins the actual fix, not just its observable effect: the cleanup path must
        // go through findByIdForUpdate (a row lock), never a plain unlocked read/save
        // of the entities the initial id-scan returned.
        UUID productId = UUID.randomUUID();
        Product product = Product.builder()
                .id(productId).slug("ceramide-facewash").name("Ceramide Facewash")
                .category(testCategory()).price(new BigDecimal("399.00"))
                .stockQuantity(5).active(true).build();
        UUID orderId = UUID.randomUUID();
        Order stale = new Order();
        stale.setId(orderId);
        stale.setStatus(OrderStatus.PENDING_PAYMENT);
        stale.addItem(new OrderItem(productId, "Ceramide Facewash", new BigDecimal("399.00"), 1));

        when(orderRepository.findIdsByStatusAndCreatedAtBefore(org.mockito.ArgumentMatchers.eq(OrderStatus.PENDING_PAYMENT), any()))
                .thenReturn(java.util.List.of(orderId));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(stale));
        when(productRepository.findById(productId)).thenReturn(Optional.of(product));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

        orderService.cancelAbandonedOrders();

        verify(orderRepository).findByIdForUpdate(orderId);
    }

    // ---------- Testing/verification pass additions ----------

    @Test
    void updateStatusRejectsPendingPaymentToPaidThroughTheGenericAdminEndpoint() {
        // The one rule this suite most needs to prove "MUST fail": the generic admin
        // status-update endpoint must never be a backdoor around Razorpay's webhook —
        // see ALLOWED_TRANSITIONS' javadoc.
        Order order = new Order();
        order.setId(UUID.randomUUID());
        order.setStatus(OrderStatus.PENDING_PAYMENT);
        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));

        assertThatThrownBy(() -> orderService.updateStatus(order.getId(), OrderStatus.PAID))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING_PAYMENT);
    }

    @Test
    void updateStatusRejectsSettingRefundedThroughTheGenericAdminEndpointEvenFromAnEligibleStatus() {
        // REFUNDED must only ever be reached via RefundService/markRefunded, never this
        // generic path — even from a status that IS otherwise refund-eligible.
        Order order = new Order();
        order.setId(UUID.randomUUID());
        order.setStatus(OrderStatus.PAID);
        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));

        assertThatThrownBy(() -> orderService.updateStatus(order.getId(), OrderStatus.REFUNDED))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PAID);
    }

    @Test
    void isRefundEligibleAcceptsExactlyThePaidLifecycleStatuses() {
        assertThat(orderService.isRefundEligible(OrderStatus.PAID)).isTrue();
        assertThat(orderService.isRefundEligible(OrderStatus.PROCESSING)).isTrue();
        assertThat(orderService.isRefundEligible(OrderStatus.SHIPPED)).isTrue();
        assertThat(orderService.isRefundEligible(OrderStatus.DELIVERED)).isTrue();
        assertThat(orderService.isRefundEligible(OrderStatus.PENDING_PAYMENT)).isFalse();
        assertThat(orderService.isRefundEligible(OrderStatus.CANCELLED)).isFalse();
        assertThat(orderService.isRefundEligible(OrderStatus.REFUNDED)).isFalse();
    }

    @Test
    void markRefundedRestocksItemsAndSetsStatusExactlyOnce() {
        UUID productId = UUID.randomUUID();
        Product product = Product.builder()
                .id(productId).slug("vitamin-c-serum").name("Vitamin C Serum")
                .category(testCategory()).price(new BigDecimal("899.00"))
                .stockQuantity(4).active(true).build();

        Order order = new Order();
        order.setId(UUID.randomUUID());
        order.setStatus(OrderStatus.PAID);
        order.addItem(new OrderItem(productId, "Vitamin C Serum", new BigDecimal("899.00"), 2));

        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        when(productRepository.findById(productId)).thenReturn(Optional.of(product));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

        orderService.markRefunded(order.getId());

        assertThat(order.getStatus()).isEqualTo(OrderStatus.REFUNDED);
        assertThat(product.getStockQuantity()).isEqualTo(6); // 4 + 2 restocked

        // A second call for the same (now-REFUNDED) order must be rejected outright —
        // this is the actual "stock restoration must not happen twice" guard: REFUNDED
        // is not in REFUND_ELIGIBLE_STATUSES, so a repeat call (e.g. a retried/duplicate
        // resolveOutcome) cannot restock again.
        assertThatThrownBy(() -> orderService.markRefunded(order.getId()))
                .isInstanceOf(IllegalStateException.class);
        assertThat(product.getStockQuantity()).isEqualTo(6); // unchanged by the rejected 2nd call
    }

    @Test
    void markRefundedRejectsAnOrderThatWasNeverRefundEligible() {
        Order order = new Order();
        order.setId(UUID.randomUUID());
        order.setStatus(OrderStatus.PENDING_PAYMENT);
        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));

        assertThatThrownBy(() -> orderService.markRefunded(order.getId()))
                .isInstanceOf(IllegalStateException.class);
    }

    // --- Phase 13 security tests: IDOR on customer-owned order access ---

    @Test
    void getMyOrderNeverReturnsAnOrderBelongingToAnotherUser() {
        // The repository call itself is ownership-scoped (findByIdAndUserId, not
        // findById) — this pins that OrderService actually calls the scoped query with
        // the CALLER's id, not the order's own userId or anything client-supplied, so
        // changing the :id in the URL to someone else's order id can't leak their order.
        UUID orderId = UUID.randomUUID();
        UUID attackerId = UUID.randomUUID(); // not the order's real owner
        when(orderRepository.findByIdAndUserId(orderId, attackerId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> orderService.getMyOrder(attackerId, orderId))
                .isInstanceOf(com.alodra.exception.ResourceNotFoundException.class);
    }

    @Test
    void getOwnedOrderEntityNeverReturnsAnOrderBelongingToAnotherUser() {
        // Same guarantee for the entity-returning variant OrderController#invoice uses —
        // an invoice PDF is exactly the kind of resource an IDOR would leak (name,
        // address, order contents), so this path gets its own explicit test rather than
        // assuming it shares getMyOrder's behavior just because it looks similar.
        UUID orderId = UUID.randomUUID();
        UUID attackerId = UUID.randomUUID();
        when(orderRepository.findByIdAndUserId(orderId, attackerId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> orderService.getOwnedOrderEntity(attackerId, orderId))
                .isInstanceOf(com.alodra.exception.ResourceNotFoundException.class);
    }

    @Test
    void getMyOrderReturnsTheOrderOnlyForItsActualOwner() {
        UUID orderId = UUID.randomUUID();
        Order order = new Order();
        order.setId(orderId);
        order.setUserId(userId);
        order.setStatus(OrderStatus.PAID);
        order.setSubtotal(BigDecimal.valueOf(100));
        order.setShippingFee(BigDecimal.ZERO);
        order.setTotal(BigDecimal.valueOf(100));
        order.setShippingAddress(address().toEntity());
        order.setCreatedAt(java.time.Instant.now());
        when(orderRepository.findByIdAndUserId(orderId, userId)).thenReturn(Optional.of(order));

        OrderDto.Response result = orderService.getMyOrder(userId, orderId);

        assertThat(result.id()).isEqualTo(orderId);
    }
}

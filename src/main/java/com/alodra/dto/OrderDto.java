package com.alodra.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.alodra.entity.Order;
import com.alodra.entity.OrderItem;
import com.alodra.repository.OrderRepository;
import com.alodra.service.OrderService;
import com.alodra.enums.OrderStatus;
import com.alodra.entity.ShippingAddress;

public class OrderDto {

    public record CheckoutRequest(
            @Valid @NotNull ShippingAddress.Request shippingAddress,
            String couponCode
    ) {}

    public record ItemResponse(
            UUID productId,
            String productName,
            int quantity,
            BigDecimal unitPrice,
            BigDecimal lineTotal
    ) {
        public static ItemResponse from(OrderItem item) {
            return new ItemResponse(item.getProductId(), item.getProductName(), item.getQuantity(),
                    item.getUnitPrice(), item.lineTotal());
        }
    }

    public record Response(
            UUID id,
            OrderStatus status,
            BigDecimal subtotal,
            String couponCode,
            BigDecimal discountAmount,
            BigDecimal shippingFee,
            BigDecimal total,
            List<ItemResponse> items,
            Instant createdAt
    ) {
        public static Response from(Order order) {
            return new Response(
                    order.getId(),
                    order.getStatus(),
                    order.getSubtotal(),
                    order.getCouponCode(),
                    order.getDiscountAmount(),
                    order.getShippingFee(),
                    order.getTotal(),
                    order.getItems().stream().map(ItemResponse::from).toList(),
                    order.getCreatedAt()
            );
        }
    }

    public record UpdateStatusRequest(
            @NotNull OrderStatus status
    ) {}

    public record ShippingAddressView(
            String recipientName,
            String phone,
            String line1,
            String line2,
            String city,
            String state,
            String postalCode,
            String country
    ) {
        public static ShippingAddressView from(ShippingAddress a) {
            return new ShippingAddressView(a.getRecipientName(), a.getPhone(), a.getLine1(), a.getLine2(),
                    a.getCity(), a.getState(), a.getPostalCode(), a.getCountry());
        }
    }

    /**
     * Admin order-list row. customerEmail/customerPhone are resolved by the caller via
     * a single batch query across the whole page (see OrderService#listForAdmin) —
     * never fetched per-row, which would be an N+1 query against the users table.
     */
    public record AdminListItem(
            UUID id,
            UUID userId,
            String customerEmail,
            String customerPhone,
            OrderStatus status,
            int itemCount,
            BigDecimal total,
            Instant createdAt,
            Instant updatedAt
    ) {
        /** itemCount must come from a batch query (see OrderRepository#countItemsByOrderIds)
         *  — never from order.getItems().size(), which would lazy-load per row. */
        public static AdminListItem from(Order order, String customerEmail, String customerPhone, int itemCount) {
            return new AdminListItem(order.getId(), order.getUserId(), customerEmail, customerPhone,
                    order.getStatus(), itemCount, order.getTotal(),
                    order.getCreatedAt(), order.getUpdatedAt());
        }
    }

    /**
     * Admin order-detail view. Reuses ItemResponse (unchanged historical line-item
     * data — never recalculated from current product prices) and adds exactly the
     * fields the customer-facing Response deliberately omits: userId (to link to the
     * admin customer page), shippingAddress (the address actually captured at order
     * time, never the customer's current saved addresses), razorpayOrderId (the only
     * payment reference this application stores — there is no separate payment
     * entity), and updatedAt (the closest thing this schema has to a "last status
     * change" timestamp — see OrderService#listForAdmin's javadoc on why this isn't a
     * full per-transition history).
     */
    public record AdminDetailResponse(
            UUID id,
            UUID userId,
            String customerEmail,
            String customerPhone,
            OrderStatus status,
            BigDecimal subtotal,
            String couponCode,
            BigDecimal discountAmount,
            BigDecimal shippingFee,
            BigDecimal total,
            List<ItemResponse> items,
            ShippingAddressView shippingAddress,
            String razorpayOrderId,
            String razorpayPaymentId,
            Instant createdAt,
            Instant updatedAt
    ) {
        public static AdminDetailResponse from(Order order, String customerEmail, String customerPhone) {
            return new AdminDetailResponse(
                    order.getId(), order.getUserId(), customerEmail, customerPhone, order.getStatus(),
                    order.getSubtotal(), order.getCouponCode(), order.getDiscountAmount(), order.getShippingFee(),
                    order.getTotal(), order.getItems().stream().map(ItemResponse::from).toList(),
                    ShippingAddressView.from(order.getShippingAddress()), order.getRazorpayOrderId(),
                    order.getRazorpayPaymentId(), order.getCreatedAt(), order.getUpdatedAt()
            );
        }
    }

    public record TrackRequest(
            @NotNull UUID orderId,
            @jakarta.validation.constraints.NotBlank String phone
    ) {}

    /** Deliberately thinner than Response — no shipping address, no coupon details — since
     * this is reachable without logging in, verified only by phone number matching. */
    public record TrackResponse(
            UUID id,
            OrderStatus status,
            BigDecimal total,
            List<ItemResponse> items,
            Instant createdAt
    ) {
        public static TrackResponse from(Order order) {
            return new TrackResponse(
                    order.getId(), order.getStatus(), order.getTotal(),
                    order.getItems().stream().map(ItemResponse::from).toList(),
                    order.getCreatedAt()
            );
        }
    }
}

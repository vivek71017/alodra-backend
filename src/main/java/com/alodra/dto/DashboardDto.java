package com.alodra.dto;

import com.alodra.enums.OrderStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.alodra.service.DashboardService;
import com.alodra.service.InventoryService;
import com.alodra.repository.OrderRepository;
import com.alodra.service.OrderService;
import com.alodra.entity.Product;
import com.alodra.entity.Refund;

public class DashboardDto {

    /** CUSTOM requires both `from` and `to` query params — see DashboardService#resolveRange. */
    public enum RangePreset {
        TODAY, LAST_7_DAYS, LAST_30_DAYS, THIS_MONTH, CUSTOM
    }

    /**
     * Headline numbers for the selected range.
     *
     * Revenue definition (applied consistently everywhere in this response, not just
     * here): grossRevenue = sum(orders.total) for orders whose status is one that is
     * ONLY reachable after a confirmed Razorpay payment — PAID, PROCESSING, SHIPPED,
     * DELIVERED, REFUNDED (see DashboardService.REVENUE_STATUSES; REFUNDED orders were
     * paid before they were refunded, so they count toward gross). netRevenue =
     * grossRevenue minus the amount of refunds that actually SUCCEEDED in the same
     * range (REQUESTED/PROCESSING/FAILED refunds moved no money and are excluded).
     * PENDING_PAYMENT orders (never paid) and CANCELLED orders are excluded from
     * revenue — with one known gap: an order can be admin-cancelled AFTER being paid
     * (OrderService's transition map allows PAID/PROCESSING -> CANCELLED without going
     * through the refund flow), and the current schema has no way to distinguish that
     * from "cancelled before payment" by status alone. Such orders are undercounted
     * here; this is a pre-existing data-modeling gap, not something Phase 6 introduces
     * or silently papers over.
     */
    public record Overview(
            BigDecimal grossRevenue,
            BigDecimal netRevenue,
            long totalOrders,
            long paidOrders,
            long pendingPaymentOrders,
            BigDecimal averageOrderValue,
            long totalCustomers,
            long newCustomers,
            BigDecimal refundedAmount,
            long refundCount
    ) {}

    public record RevenuePoint(Instant bucketStart, BigDecimal revenue) {}

    public record OrderPoint(Instant bucketStart, long orders) {}

    public record StatusCount(OrderStatus status, long count) {}

    /** Historical snapshot data (order_item.productName/unitPrice at time of sale) —
     *  never the current Product row. See OrderRepository#productSalesInRange. */
    public record TopProduct(UUID productId, String productName, long quantitySold, BigDecimal revenue) {}

    /**
     * Reflects each product's CURRENT category assignment, not the category it was in
     * at the time of sale — order_items has no historical category snapshot, and
     * adding one is a schema change out of Phase 6's scope. If an admin has since moved
     * a product to a different category, past sales attributed here follow the move.
     */
    public record TopCategory(UUID categoryId, String categoryName, long quantitySold, BigDecimal revenue) {}

    public record CustomerMetrics(
            long totalCustomers,
            long newCustomers,
            long enabledCustomers,
            long disabledCustomers
    ) {}

    /** counts are refund ATTEMPTS created in the range (see Refund's javadoc — a
     *  FAILED attempt followed by a retry is two rows), not orders. refundRatePercent
     *  is succeededCount / paidOrders in the same range, expressed as a percentage
     *  (null when paidOrders is 0 — there is nothing to divide by). */
    public record RefundMetrics(
            long refundCount,
            long requestedCount,
            long processingCount,
            long succeededCount,
            long failedCount,
            BigDecimal refundedAmount,
            BigDecimal refundRatePercent
    ) {}

    public record RecentOrder(
            UUID orderId,
            String customerEmail,
            String customerPhone,
            BigDecimal total,
            OrderStatus status,
            Instant createdAt
    ) {}

    /** Threshold is admin-configurable (Phase 7) — see InventoryService's
     *  getLowStockThreshold, which DashboardService now reads instead of a hardcoded
     *  value. This is still just a simple watchlist indicator, not inventory
     *  management. */
    public record LowStockProduct(UUID productId, String name, int stockQuantity) {}

    public record DashboardResponse(
            RangePreset range,
            Instant from,
            Instant to,
            Overview overview,
            List<RevenuePoint> revenueSeries,
            List<OrderPoint> orderSeries,
            List<StatusCount> orderStatusBreakdown,
            List<TopProduct> topProducts,
            List<TopCategory> topCategories,
            CustomerMetrics customerMetrics,
            RefundMetrics refundMetrics,
            List<RecentOrder> recentOrders,
            List<LowStockProduct> lowStockProducts
    ) {}
}

package com.alodra.service;

import com.alodra.service.InventoryService;
import com.alodra.entity.Order;
import com.alodra.repository.OrderRepository;
import com.alodra.enums.OrderStatus;
import com.alodra.entity.Product;
import com.alodra.repository.ProductRepository;
import com.alodra.repository.RefundRepository;
import com.alodra.enums.RefundStatus;
import com.alodra.enums.Role;
import com.alodra.entity.User;
import com.alodra.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import com.alodra.dto.DashboardDto;
import com.alodra.entity.OrderItem;
import com.alodra.entity.Refund;

/**
 * Read-only aggregation over the same Order/Refund/User/Product data Phase 3/4/5
 * already built — no new payment/refund concept, no second audit system, nothing here
 * ever mutates a row. See DashboardDto's Overview javadoc for the authoritative revenue
 * definition applied throughout this class.
 *
 * Date-range boundaries (TODAY/LAST_7_DAYS/LAST_30_DAYS/THIS_MONTH) are computed in
 * UTC — the application has no per-admin or business timezone setting anywhere in the
 * current schema/config, so "today" here means the UTC calendar day, not IST or the
 * viewing admin's local day. This is a known, documented simplification, not a bug.
 */
@Service
@RequiredArgsConstructor
public class DashboardService {

    /** Statuses only reachable after a confirmed Razorpay payment webhook — see
     *  OrderService's ALLOWED_TRANSITIONS/REFUND_ELIGIBLE_STATUSES javadoc, which this
     *  mirrors (plus REFUNDED, which was paid before it was refunded). The single
     *  authoritative revenue/"paid orders" status set for the whole dashboard. */
    private static final EnumSet<OrderStatus> REVENUE_STATUSES = EnumSet.of(
            OrderStatus.PAID, OrderStatus.PROCESSING, OrderStatus.SHIPPED,
            OrderStatus.DELIVERED, OrderStatus.REFUNDED
    );

    /** Low-stock threshold now comes from InventoryService (Phase 7) — see
     *  buildLowStock below — not a hardcoded constant. Kept out of this class entirely
     *  so there is exactly one place the threshold is parsed/defaulted, not a second
     *  copy of that logic living here. */
    private static final int LOW_STOCK_LIMIT = 10;
    private static final int TOP_PRODUCTS_LIMIT = 10;

    /** Ranges longer than this use weekly buckets instead of daily, so a 6-month custom
     *  range doesn't return 180 near-empty daily points. */
    private static final long DAILY_BUCKET_MAX_DAYS = 31;

    private final OrderRepository orderRepository;
    private final UserRepository userRepository;
    private final RefundRepository refundRepository;
    private final ProductRepository productRepository;
    private final InventoryService inventoryService;

    @Transactional(readOnly = true)
    public DashboardDto.DashboardResponse getDashboard(DashboardDto.RangePreset range, Instant customFrom, Instant customTo) {
        Instant[] bounds = resolveRange(range, customFrom, customTo);
        Instant from = bounds[0];
        Instant to = bounds[1];
        String bucket = ChronoUnit.DAYS.between(from, to) > DAILY_BUCKET_MAX_DAYS ? "week" : "day";

        // Computed once, reused by both the overview's refund numbers and the full
        // refund-metrics breakdown below — avoids issuing the same two queries twice.
        Map<RefundStatus, Long> refundStatusCounts = fetchRefundStatusCounts(from, to);
        BigDecimal refundedAmount = refundRepository.sumAmountByStatusAndCreatedAtBetween(RefundStatus.SUCCEEDED, from, to);

        DashboardDto.Overview overview = buildOverview(from, to, refundStatusCounts, refundedAmount);
        List<DashboardDto.RevenuePoint> revenueSeries = buildRevenueSeries(bucket, from, to);
        List<DashboardDto.OrderPoint> orderSeries = buildOrderSeries(bucket, from, to);
        List<DashboardDto.StatusCount> statusBreakdown = buildStatusBreakdown(from, to);

        // One query for per-product sales, reused for both top products AND the
        // category rollup below — avoids running the join twice.
        List<Object[]> productSales = orderRepository.productSalesInRange(new ArrayList<>(REVENUE_STATUSES), from, to);
        List<DashboardDto.TopProduct> topProducts = buildTopProducts(productSales);
        List<DashboardDto.TopCategory> topCategories = buildTopCategories(productSales);

        DashboardDto.CustomerMetrics customerMetrics = buildCustomerMetrics(from, to);
        DashboardDto.RefundMetrics refundMetrics = buildRefundMetrics(refundStatusCounts, refundedAmount, overview.paidOrders());
        List<DashboardDto.RecentOrder> recentOrders = buildRecentOrders();
        List<DashboardDto.LowStockProduct> lowStock = buildLowStock();

        return new DashboardDto.DashboardResponse(range, from, to, overview, revenueSeries, orderSeries,
                statusBreakdown, topProducts, topCategories, customerMetrics, refundMetrics, recentOrders, lowStock);
    }

    // --- range resolution ---

    private Instant[] resolveRange(DashboardDto.RangePreset range, Instant customFrom, Instant customTo) {
        Instant now = Instant.now();
        LocalDate today = LocalDate.now(ZoneOffset.UTC);

        return switch (range) {
            case TODAY -> new Instant[]{today.atStartOfDay(ZoneOffset.UTC).toInstant(), now};
            case LAST_7_DAYS -> new Instant[]{now.minus(7, ChronoUnit.DAYS), now};
            case LAST_30_DAYS -> new Instant[]{now.minus(30, ChronoUnit.DAYS), now};
            case THIS_MONTH -> new Instant[]{today.withDayOfMonth(1).atStartOfDay(ZoneOffset.UTC).toInstant(), now};
            case CUSTOM -> {
                if (customFrom == null || customTo == null) {
                    throw new IllegalArgumentException("A custom range requires both 'from' and 'to'");
                }
                if (customFrom.isAfter(customTo)) {
                    throw new IllegalArgumentException("'from' must not be after 'to'");
                }
                yield new Instant[]{customFrom, customTo};
            }
        };
    }

    // --- overview ---

    private DashboardDto.Overview buildOverview(Instant from, Instant to,
                                                 Map<RefundStatus, Long> refundStatusCounts, BigDecimal refundedAmount) {
        List<OrderStatus> revenueStatuses = new ArrayList<>(REVENUE_STATUSES);

        BigDecimal grossRevenue = orderRepository.sumTotalByStatusInAndCreatedAtBetween(revenueStatuses, from, to);
        BigDecimal netRevenue = grossRevenue.subtract(refundedAmount);

        long totalOrders = orderRepository.countByCreatedAtBetween(from, to);
        long paidOrders = orderRepository.countByStatusInAndCreatedAtBetween(revenueStatuses, from, to);
        long pendingPaymentOrders = orderRepository.countByStatusAndCreatedAtBetween(OrderStatus.PENDING_PAYMENT, from, to);

        BigDecimal averageOrderValue = paidOrders == 0
                ? BigDecimal.ZERO
                : grossRevenue.divide(BigDecimal.valueOf(paidOrders), 2, RoundingMode.HALF_UP);

        long totalCustomers = userRepository.countByRole(Role.CUSTOMER);
        long newCustomers = userRepository.countByRoleAndCreatedAtBetween(Role.CUSTOMER, from, to);

        long refundCountInRange = refundStatusCounts.values().stream().mapToLong(Long::longValue).sum();

        return new DashboardDto.Overview(grossRevenue, netRevenue, totalOrders, paidOrders, pendingPaymentOrders,
                averageOrderValue, totalCustomers, newCustomers, refundedAmount, refundCountInRange);
    }

    // --- time series ---

    private List<DashboardDto.RevenuePoint> buildRevenueSeries(String bucket, Instant from, Instant to) {
        List<String> statusNames = REVENUE_STATUSES.stream().map(Enum::name).toList();
        return orderRepository.revenueSeries(bucket, statusNames, from, to).stream()
                .map(row -> new DashboardDto.RevenuePoint(toInstant(row[0]), (BigDecimal) row[1]))
                .toList();
    }

    private List<DashboardDto.OrderPoint> buildOrderSeries(String bucket, Instant from, Instant to) {
        return orderRepository.orderSeries(bucket, from, to).stream()
                .map(row -> new DashboardDto.OrderPoint(toInstant(row[0]), ((Number) row[1]).longValue()))
                .toList();
    }

    /** Native date_trunc results can come back as Timestamp, OffsetDateTime, or
     *  Instant depending on the JDBC/Hibernate type mapping in play — handled
     *  defensively here rather than assuming one specific type. */
    private Instant toInstant(Object value) {
        if (value instanceof Instant instant) return instant;
        if (value instanceof Timestamp ts) return ts.toInstant();
        if (value instanceof OffsetDateTime odt) return odt.toInstant();
        if (value instanceof java.time.LocalDateTime ldt) return ldt.toInstant(ZoneOffset.UTC);
        throw new IllegalStateException("Unexpected bucket value type: " + value.getClass());
    }

    // --- order status distribution ---

    private List<DashboardDto.StatusCount> buildStatusBreakdown(Instant from, Instant to) {
        Map<OrderStatus, Long> counts = new EnumMap<>(OrderStatus.class);
        for (OrderStatus s : OrderStatus.values()) counts.put(s, 0L);
        for (Object[] row : orderRepository.countByStatusGroupedInRange(from, to)) {
            counts.put((OrderStatus) row[0], ((Number) row[1]).longValue());
        }
        return counts.entrySet().stream()
                .map(e -> new DashboardDto.StatusCount(e.getKey(), e.getValue()))
                .toList();
    }

    // --- top products / categories ---

    private List<DashboardDto.TopProduct> buildTopProducts(List<Object[]> productSales) {
        return productSales.stream()
                .limit(TOP_PRODUCTS_LIMIT)
                .map(row -> new DashboardDto.TopProduct(
                        (UUID) row[0], (String) row[1], ((Number) row[2]).longValue(), (BigDecimal) row[3]))
                .toList();
    }

    /**
     * Rolls product-level sales up to categories in Java, not JPQL — OrderItem has no
     * mapped relation to Product (only a raw productId, same reasoning as Order's raw
     * userId elsewhere in this codebase), so a single cross-entity JPQL join isn't
     * available. Instead: one batch fetch of the (bounded — only products that appear
     * in productSales, i.e. products actually sold in the range) Product rows by id,
     * then sum in memory. This is a batch lookup bounded by distinct products sold, not
     * a full-table or per-order-item read, so it doesn't reintroduce the N+1/full-table
     * problem this phase is otherwise careful to avoid.
     */
    private List<DashboardDto.TopCategory> buildTopCategories(List<Object[]> productSales) {
        if (productSales.isEmpty()) return List.of();

        List<UUID> productIds = productSales.stream().map(row -> (UUID) row[0]).toList();
        Map<UUID, Product> productsById = productRepository.findAllById(productIds).stream()
                .collect(Collectors.toMap(Product::getId, p -> p));

        record Accum(UUID categoryId, String categoryName, long[] qty, BigDecimal[] revenue) {}
        Map<UUID, Accum> byCategory = new LinkedHashMap<>();

        for (Object[] row : productSales) {
            UUID productId = (UUID) row[0];
            long quantity = ((Number) row[2]).longValue();
            BigDecimal revenue = (BigDecimal) row[3];

            Product product = productsById.get(productId);
            // A product referenced by a historical order item may since have been
            // deleted — there is no hard-delete path in this codebase today (only
            // soft deactivate), but this guard avoids an NPE if that ever changes.
            if (product == null) continue;

            UUID categoryId = product.getCategory().getId();
            String categoryName = product.getCategory().getName();

            Accum acc = byCategory.computeIfAbsent(categoryId,
                    id -> new Accum(categoryId, categoryName, new long[]{0}, new BigDecimal[]{BigDecimal.ZERO}));
            acc.qty()[0] += quantity;
            acc.revenue()[0] = acc.revenue()[0].add(revenue);
        }

        return byCategory.values().stream()
                .map(acc -> new DashboardDto.TopCategory(acc.categoryId(), acc.categoryName(), acc.qty()[0], acc.revenue()[0]))
                .sorted(Comparator.comparing(DashboardDto.TopCategory::revenue).reversed())
                .toList();
    }

    // --- customers ---

    private DashboardDto.CustomerMetrics buildCustomerMetrics(Instant from, Instant to) {
        long total = userRepository.countByRole(Role.CUSTOMER);
        long newCustomers = userRepository.countByRoleAndCreatedAtBetween(Role.CUSTOMER, from, to);
        long enabled = userRepository.countByRoleAndEnabled(Role.CUSTOMER, true);
        long disabled = userRepository.countByRoleAndEnabled(Role.CUSTOMER, false);
        return new DashboardDto.CustomerMetrics(total, newCustomers, enabled, disabled);
    }

    // --- refunds ---

    private Map<RefundStatus, Long> fetchRefundStatusCounts(Instant from, Instant to) {
        Map<RefundStatus, Long> counts = new EnumMap<>(RefundStatus.class);
        for (RefundStatus s : RefundStatus.values()) counts.put(s, 0L);
        for (Object[] row : refundRepository.countByStatusGroupedInRange(from, to)) {
            counts.put((RefundStatus) row[0], ((Number) row[1]).longValue());
        }
        return counts;
    }

    private DashboardDto.RefundMetrics buildRefundMetrics(Map<RefundStatus, Long> counts, BigDecimal refundedAmount,
                                                            long paidOrdersInRange) {
        long total = counts.values().stream().mapToLong(Long::longValue).sum();
        long succeeded = counts.get(RefundStatus.SUCCEEDED);

        BigDecimal refundRate = paidOrdersInRange == 0
                ? null
                : BigDecimal.valueOf(succeeded)
                        .divide(BigDecimal.valueOf(paidOrdersInRange), 4, RoundingMode.HALF_UP)
                        .multiply(BigDecimal.valueOf(100))
                        .setScale(2, RoundingMode.HALF_UP);

        return new DashboardDto.RefundMetrics(total, counts.get(RefundStatus.REQUESTED), counts.get(RefundStatus.PROCESSING),
                succeeded, counts.get(RefundStatus.FAILED), refundedAmount, refundRate);
    }

    // --- recent orders ---

    private List<DashboardDto.RecentOrder> buildRecentOrders() {
        List<Order> orders = orderRepository.findTop10ByOrderByCreatedAtDesc();
        if (orders.isEmpty()) return List.of();

        List<UUID> userIds = orders.stream().map(Order::getUserId).distinct().toList();
        Map<UUID, User> usersById = userRepository.findAllById(userIds).stream()
                .collect(Collectors.toMap(User::getId, u -> u));

        return orders.stream()
                .map(o -> {
                    User customer = usersById.get(o.getUserId());
                    return new DashboardDto.RecentOrder(o.getId(),
                            customer != null ? customer.getEmail() : null,
                            customer != null ? customer.getPhone() : null,
                            o.getTotal(), o.getStatus(), o.getCreatedAt());
                })
                .toList();
    }

    // --- low stock ---

    /** Threshold now comes from InventoryService (Phase 7's configurable setting) —
     *  see that class's getLowStockThreshold javadoc. This list itself is unchanged: a
     *  single combined "at or below threshold" watchlist (0-stock products included),
     *  same shape as before Phase 7 — only the threshold's source changed. */
    private List<DashboardDto.LowStockProduct> buildLowStock() {
        int threshold = inventoryService.getLowStockThreshold();
        Pageable limit = PageRequest.of(0, LOW_STOCK_LIMIT);
        return productRepository.findLowStock(threshold, limit).stream()
                .map(p -> new DashboardDto.LowStockProduct(p.getId(), p.getName(), p.getStockQuantity()))
                .toList();
    }
}

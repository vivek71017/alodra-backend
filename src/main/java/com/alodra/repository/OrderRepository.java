package com.alodra.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import com.alodra.enums.RefundStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.alodra.service.DashboardService;
import com.alodra.entity.Order;
import com.alodra.entity.OrderItem;
import com.alodra.service.OrderService;
import com.alodra.enums.OrderStatus;
import com.alodra.service.PaymentService;
import com.alodra.entity.Product;
import com.alodra.entity.Refund;
import com.alodra.service.RefundService;
import com.alodra.entity.User;

public interface OrderRepository extends JpaRepository<Order, UUID> {
    Page<Order> findByUserId(UUID userId, Pageable pageable);
    Optional<Order> findByIdAndUserId(UUID id, UUID userId);
    Page<Order> findByStatus(OrderStatus status, Pageable pageable);
    Optional<Order> findByRazorpayOrderId(String razorpayOrderId);

    /**
     * Same reasoning and same row-lock as findByIdForUpdate below — the webhook
     * handler and the abandoned-order cleanup job race for the same PENDING_PAYMENT
     * order (see PaymentService#handleRazorpayWebhook and
     * OrderService#cancelAbandonedOrders), and only one of them may win. Locked by
     * razorpayOrderId directly (a unique column, indexed) rather than the two-step
     * "unlocked lookup by razorpayOrderId, then locked re-fetch by id" — same net
     * effect, one round trip instead of two.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Order o where o.razorpayOrderId = :razorpayOrderId")
    Optional<Order> findByRazorpayOrderIdForUpdate(@Param("razorpayOrderId") String razorpayOrderId);

    long countByStatus(OrderStatus status);

    /** Same purpose as the old unlocked findByStatusAndCreatedAtBefore, but returns only
     *  ids — used by the cleanup job to get a candidate list without holding a lock on
     *  any of them yet (see OrderService#cancelAbandonedOrders, which then locks and
     *  re-verifies each one individually via findByIdForUpdate before acting on it). */
    @Query("select o.id from Order o where o.status = :status and o.createdAt < :cutoff")
    List<UUID> findIdsByStatusAndCreatedAtBefore(@Param("status") OrderStatus status, @Param("cutoff") Instant cutoff);

    /**
     * Row-locking read for the refund flow only (RefundService) — same reasoning as
     * ProductRepository#findByIdForUpdate: two concurrent refund requests for the same
     * order must not both pass the "not already refunded" eligibility check before
     * either persists its REQUESTED row. Never use for ordinary reads.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Order o where o.id = :id")
    Optional<Order> findByIdForUpdate(@Param("id") UUID id);

    @Query("select coalesce(sum(o.subtotal), 0) from Order o where o.status in :statuses")
    BigDecimal sumSubtotalByStatusIn(@Param("statuses") List<OrderStatus> statuses);

    @Query("""
           select case when count(oi) > 0 then true else false end
           from Order o join o.items oi
           where o.userId = :userId and oi.productId = :productId and o.status in :statuses
           """)
    boolean existsPurchaseByUserAndProduct(@Param("userId") UUID userId, @Param("productId") UUID productId,
                                            @Param("statuses") List<OrderStatus> statuses);

    /**
     * Admin order search. "q" matches the order id (full or partial, cast to text —
     * order ids are UUIDs, and the admin UI already shows a truncated 8-char prefix, so
     * a partial match needs to work), the order's own captured shippingAddress.phone
     * (always present, no join needed), or a customer email/phone via a subquery
     * against User — no join is used because Order has no mapped @ManyToOne to User
     * (only a raw userId column), and adding one would be a schema-touching change well
     * beyond what a search filter needs. This subquery approach costs nothing extra:
     * Postgres can push the User predicate down and use idx_users_email/idx_users_phone
     * (added in the phone-auth migration) same as a join would.
     */
    @Query("""
           select o from Order o
           where (:q = ''
                  or cast(o.id as string) like concat('%', :q, '%')
                  or o.shippingAddress.phone like concat('%', :q, '%')
                  or o.userId in (
                        select u.id from User u
                        where lower(u.email) like lower(concat('%', :q, '%'))
                           or u.phone like concat('%', :q, '%')
                     ))
             and (cast(:status as string) is null or o.status = :status)
             and (cast(:from as timestamp) is null or o.createdAt >= :from)
             and (cast(:to as timestamp) is null or o.createdAt <= :to)
           order by o.createdAt desc
           """)
    Page<Order> search(
            @Param("q") String query,
            @Param("status") OrderStatus status,
            @Param("from") Instant from,
            @Param("to") Instant to,
            Pageable pageable
    );

    /**
     * Admin payments list search — deliberately a separate query from search() above
     * (used by the Orders page), not a modification of it, so Phase 3's already-working
     * Orders page behavior is untouched. Extends "q" to also match razorpayOrderId/
     * razorpayPaymentId (both plain columns, no join needed), and adds an optional
     * refund-status filter via an EXISTS subquery against Refund — the same
     * cross-entity-subquery pattern already used above for the User email/phone match,
     * not a new technique. "refundStatus = null" (via the boolean flag below) means
     * "no refund exists for this order" — a real, useful filter state ("show me
     * payments that haven't been refunded"), distinct from filtering by an actual
     * RefundStatus value.
     */
    @Query("""
       select o from Order o
       where (:q = ''
              or cast(o.id as string) like concat('%', :q, '%')
              or o.razorpayOrderId like concat('%', :q, '%')
              or o.razorpayPaymentId like concat('%', :q, '%')
              or o.userId in (
                    select u.id from User u
                    where lower(u.email) like lower(concat('%', :q, '%'))
                       or u.phone like concat('%', :q, '%')
                 ))
         and (cast(:orderStatus as string) is null or o.status = :orderStatus)
         and (cast(:from as timestamp) is null or o.createdAt >= :from)
         and (cast(:to as timestamp) is null or o.createdAt <= :to)
         and (:filterByNoRefund = false or not exists (
                select 1 from Refund r where r.orderId = o.id
             ))
         and (cast(:refundStatus as string) is null or exists (
                select 1 from Refund r
                where r.orderId = o.id
                  and r.status = :refundStatus
             ))
       order by o.createdAt desc
       """)
    Page<Order> searchPayments(
            @Param("q") String query,
            @Param("orderStatus") OrderStatus orderStatus,
            @Param("refundStatus") com.alodra.enums.RefundStatus refundStatus,
            @Param("filterByNoRefund") boolean filterByNoRefund,
            @Param("from") Instant from,
            @Param("to") Instant to,
            Pageable pageable
    );

    /**
     * Batch item-count for a page of orders — used only by the admin list view, so it
     * never has to touch each Order's lazy items collection (which would issue one
     * SELECT per order — exactly the N+1 this method exists to avoid). One query for
     * the whole page, regardless of page size.
     */
    @Query("select oi.order.id, count(oi) from OrderItem oi where oi.order.id in :orderIds group by oi.order.id")
    List<Object[]> countItemsByOrderIds(@Param("orderIds") List<UUID> orderIds);

    // --- Phase 6: dashboard/analytics reads. All read-only; nothing here mutates an
    // order or duplicates the refund/payment workflow. See DashboardService for how
    // these are combined and for the revenue/order definitions applied on top of them.

    /**
     * All-time gross revenue by the corrected definition (orders.total, not subtotal —
     * see sumSubtotalByStatusIn's javadoc-less original bug). Kept as a distinct method
     * rather than editing sumSubtotalByStatusIn, which stays exactly as-is for whatever
     * else may still reference it.
     */
    @Query("select coalesce(sum(o.total), 0) from Order o where o.status in :statuses")
    BigDecimal sumTotalByStatusIn(@Param("statuses") List<OrderStatus> statuses);

    /** Gross revenue for a date range — same statuses/definition as sumTotalByStatusIn,
     *  scoped to o.createdAt between :from and :to. */
    @Query("select coalesce(sum(o.total), 0) from Order o where o.status in :statuses and o.createdAt between :from and :to")
    BigDecimal sumTotalByStatusInAndCreatedAtBetween(@Param("statuses") List<OrderStatus> statuses,
                                                       @Param("from") Instant from, @Param("to") Instant to);

    /** Total orders placed in range, every status included — this is a volume/traffic
     *  count, deliberately NOT the same thing as "paid orders" (see the statuses-scoped
     *  overload below). Used for the "Orders over time" series and the overview's
     *  "Total orders" card. */
    long countByCreatedAtBetween(Instant from, Instant to);

    /** Orders in range whose status is in the given set — used for "Paid orders" and
     *  for order-status-scoped counts more generally. */
    long countByStatusInAndCreatedAtBetween(List<OrderStatus> statuses, Instant from, Instant to);

    long countByStatusAndCreatedAtBetween(OrderStatus status, Instant from, Instant to);

    /**
     * Revenue time series, bucketed with PostgreSQL's date_trunc. :bucket must be
     * "day" or "week" — DashboardService is the only caller and only ever passes one of
     * those two literals (never user input), so this isn't a SQL-injection surface.
     * Only orders in the gross-revenue status set are included, consistent with
     * sumTotalByStatusInAndCreatedAtBetween.
     */
    @Query(value = """
           select date_trunc(:bucket, created_at) as bucket, coalesce(sum(total), 0) as revenue
           from orders
           where status in (:statuses) and created_at between :from and :to
           group by bucket
           order by bucket
           """, nativeQuery = true)
    List<Object[]> revenueSeries(@Param("bucket") String bucket, @Param("statuses") List<String> statuses,
                                  @Param("from") Instant from, @Param("to") Instant to);

    /** Order-count time series, same bucketing — ALL statuses (volume, not "successful
     *  orders"), matching countByCreatedAtBetween's definition above. */
    @Query(value = """
           select date_trunc(:bucket, created_at) as bucket, count(*) as orders
           from orders
           where created_at between :from and :to
           group by bucket
           order by bucket
           """, nativeQuery = true)
    List<Object[]> orderSeries(@Param("bucket") String bucket, @Param("from") Instant from, @Param("to") Instant to);

    /** Order-status distribution for the range — real counts, one row per status that
     *  actually occurs (statuses with zero orders in range simply don't appear; the
     *  service fills them in as zero rather than the query inventing rows). */
    @Query("select o.status, count(o) from Order o where o.createdAt between :from and :to group by o.status")
    List<Object[]> countByStatusGroupedInRange(@Param("from") Instant from, @Param("to") Instant to);

    /**
     * Per-product quantity/revenue for the range, from the historical order_item
     * snapshot (productName, unitPrice) — never the current Product row, so a later
     * price change or rename never rewrites past sales. max(oi.productName) picks one
     * representative label per productId (relevant only in the rare case a product was
     * renamed between two orders in the same range); grouping by productId alone (not
     * productId+productName) is what keeps a renamed product as a single row instead of
     * splitting its sales across two. Unbounded (no Pageable) — DashboardService both
     * takes the top N for "top products" and reuses the full result to roll sales up by
     * category (see its javadoc for why that's a Java-side join, not a JPQL one).
     */
    @Query("""
           select oi.productId, max(oi.productName), sum(oi.quantity), sum(oi.unitPrice * oi.quantity)
           from OrderItem oi join oi.order o
           where o.status in :statuses and o.createdAt between :from and :to
           group by oi.productId
           order by sum(oi.quantity) desc
           """)
    List<Object[]> productSalesInRange(@Param("statuses") List<OrderStatus> statuses,
                                        @Param("from") Instant from, @Param("to") Instant to);

    /** Most recent orders overall, for the dashboard's "Recent orders" panel — not
     *  date-range-scoped (an admin opening the dashboard wants to see what just
     *  happened regardless of the selected analytics window). */
    List<Order> findTop10ByOrderByCreatedAtDesc();
}

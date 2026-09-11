package com.alodra.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.alodra.service.DashboardService;
import com.alodra.service.PaymentAdminService;
import com.alodra.entity.Refund;
import com.alodra.service.RefundService;
import com.alodra.enums.RefundStatus;
import com.alodra.service.RefundTransactionService;

public interface RefundRepository extends JpaRepository<Refund, UUID> {
    List<Refund> findByOrderIdOrderByCreatedAtDesc(UUID orderId);

    /**
     * The duplicate-refund guard: any row still in REQUESTED or PROCESSING means an
     * earlier attempt hasn't resolved yet. RefundService checks this (while holding the
     * order's row lock) before ever calling Razorpay for a new attempt.
     */
    Optional<Refund> findFirstByOrderIdAndStatusIn(UUID orderId, List<RefundStatus> statuses);

    boolean existsByOrderIdAndStatus(UUID orderId, RefundStatus status);

    /** Batch lookup for the admin payments list — one query for the whole page,
     *  grouped/reduced to "most recent refund per order" by the caller (see
     *  PaymentAdminService), never a per-row query. */
    List<Refund> findByOrderIdIn(List<UUID> orderIds);

    // --- Phase 6: dashboard/analytics reads. Purely read-only — RefundService and
    // RefundTransactionService (the only code that ever mutates a Refund row) are
    // untouched.

    /** Refund attempts created within the range, grouped by status — one row per
     *  status that actually occurs; DashboardService fills in zero for the rest. */
    @Query("select r.status, count(r) from Refund r where r.createdAt between :from and :to group by r.status")
    List<Object[]> countByStatusGroupedInRange(@Param("from") Instant from, @Param("to") Instant to);

    /** Refunded amount for the range — SUCCEEDED only, since that's the only status
     *  that represents money actually returned (see RefundStatus's javadoc: REQUESTED/
     *  PROCESSING haven't resolved, FAILED never moved money). This is what
     *  DashboardService subtracts from gross revenue to get net revenue. Bound as a
     *  parameter (not a hardcoded 'SUCCEEDED' string literal) to match this codebase's
     *  existing convention for enum comparisons elsewhere (e.g. existsByOrderIdAndStatus
     *  above, OrderRepository.searchPayments' :refundStatus) — a literal enum-vs-string
     *  JPQL comparison relies on Hibernate-specific coercion that isn't part of the
     *  portable JPQL spec, so a bound RefundStatus parameter is both safer and
     *  consistent with the rest of the codebase. */
    @Query("select coalesce(sum(r.amount), 0) from Refund r where r.status = :status and r.createdAt between :from and :to")
    BigDecimal sumAmountByStatusAndCreatedAtBetween(@Param("status") RefundStatus status,
                                                      @Param("from") Instant from, @Param("to") Instant to);
}

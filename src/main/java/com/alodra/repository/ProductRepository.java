package com.alodra.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.alodra.service.InventoryService;
import com.alodra.enums.InventoryStatus;
import com.alodra.service.OrderService;
import com.alodra.entity.Product;
import com.alodra.service.ProductService;

public interface ProductRepository extends JpaRepository<Product, UUID> {

    Optional<Product> findBySlugAndActiveTrue(String slug);

    /**
     * Row-locking read for the stock-check-then-decrement path in
     * OrderService#checkout, and nowhere else. Blocks a second concurrent
     * checkout on the same product until the first transaction commits (or
     * rolls back), so the "enough stock?" check and the decrement it guards
     * are atomic instead of racing — see the audit's High-1 finding. Never
     * use this for read-only lookups (product detail page, cart display,
     * etc.) — that would serialize unrelated reads for no reason.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Product p where p.id = :id")
    Optional<Product> findByIdForUpdate(@Param("id") UUID id);

    /**
     * Public catalog listing/search/filter — backs GET /api/v1/products. :categoryId,
     * :q, :minPrice, and :maxPrice are all optional and independent (same
     * nullable-param idiom already used by searchInventory below), so any combination
     * supplied together is applied together (AND), not one silently overriding another.
     */
    @Query("""
           select p from Product p
           where p.active = true
             and (:categoryId is null or p.category.id = :categoryId)
             and (:q is null or lower(p.name) like lower(concat('%', cast(:q as string), '%'))
                  or lower(p.activeIngredient) like lower(concat('%', cast(:q as string), '%')))
             and (:minPrice is null or p.price >= :minPrice)
             and (:maxPrice is null or p.price <= :maxPrice)
           """)
    Page<Product> search(@Param("categoryId") UUID categoryId, @Param("q") String query,
                         @Param("minPrice") java.math.BigDecimal minPrice,
                         @Param("maxPrice") java.math.BigDecimal maxPrice,
                         Pageable pageable);

    /** Backs the admin Categories page's "N active products" warning before deactivation. */
    long countByCategory_IdAndActiveTrue(UUID categoryId);

    /**
     * Phase 6 dashboard's low-stock panel (a single combined "at or below threshold"
     * watchlist) AND Phase 7's InventoryService both call this with the same
     * admin-configurable threshold (see InventoryService#getLowStockThreshold) — there
     * is exactly one threshold value in the system, just two different presentations of
     * it (this flat watchlist vs. the Inventory page's 3-way IN_STOCK/LOW_STOCK/
     * OUT_OF_STOCK classification in searchInventory below). Active products only,
     * lowest stock first, capped by the caller's Pageable so this never returns the
     * entire catalog.
     */
    @Query("select p from Product p where p.active = true and p.stockQuantity <= :threshold order by p.stockQuantity asc")
    List<Product> findLowStock(@Param("threshold") int threshold, Pageable pageable);

    /**
     * Backs the admin Inventory page (Phase 7): optional name search, optional 3-way
     * status filter (see InventoryStatus#classify — the WHERE clause below encodes the
     * exact same IN_STOCK/LOW_STOCK/OUT_OF_STOCK boundaries, kept in sync by hand since
     * JPQL can't call a Java static method). :status is a plain String ("IN_STOCK" /
     * "LOW_STOCK" / "OUT_OF_STOCK" / null for "all") compared against string literals —
     * NOT an enum-typed column comparison, so this doesn't have the Hibernate-coercion
     * concern the Phase 6 review flagged for RefundRepository's original SUCCEEDED
     * literal; there's no ambiguity in comparing two plain strings.
     *
     * "join fetch p.category" avoids the N+1 that would otherwise happen from reading
     * category.getName() per row while mapping this page to DTOs (Product.category is
     * LAZY) — safe with pagination here because it's a @ManyToOne (to-one) fetch join,
     * not a to-many one, so there's no row-multiplication/in-memory-pagination problem.
     * Explicit countQuery (without the fetch join, which a count doesn't need) rather
     * than relying on Spring Data's automatic fetch-join stripping, for certainty.
     *
     * Deliberately does NOT filter by p.active = true, unlike search() above — an admin
     * managing inventory needs to see (and restock) a deactivated product too.
     */
    @Query(
            value = """
                    select p from Product p
                    join fetch p.category
                    where (:q is null or lower(p.name) like lower(concat('%', cast(:q as string), '%')))
                      and (
                           :status is null
                           or (:status = 'OUT_OF_STOCK' and p.stockQuantity = 0)
                           or (:status = 'LOW_STOCK' and p.stockQuantity > 0 and p.stockQuantity <= :threshold)
                           or (:status = 'IN_STOCK' and p.stockQuantity > :threshold)
                      )
                    order by p.name asc
                    """,
            countQuery = """
                    select count(p) from Product p
                    where (:q is null or lower(p.name) like lower(concat('%', cast(:q as string), '%')))
                      and (
                           :status is null
                           or (:status = 'OUT_OF_STOCK' and p.stockQuantity = 0)
                           or (:status = 'LOW_STOCK' and p.stockQuantity > 0 and p.stockQuantity <= :threshold)
                           or (:status = 'IN_STOCK' and p.stockQuantity > :threshold)
                      )
                    """
    )
    Page<Product> searchInventory(@Param("q") String q, @Param("status") String status,
                                  @Param("threshold") int threshold, Pageable pageable);

    /**
     * Phase 12: the ONLY basis for the "Bestseller" badge — real units sold from
     * orders that actually reached a paid lifecycle status, never a guess or a
     * hardcoded flag (see the master brief's "do not claim Best Seller unless the
     * backend has a reliable basis for it"). Bounded by :limit (top N globally by
     * quantity sold) rather than returning the whole catalog ranked, so this stays a
     * single small query regardless of catalog size; ProductService checks each page's
     * products for membership in this small set rather than joining it into the main
     * paginated query. order_items has no direct FK filter on order status, so this
     * joins back to orders and checks status in the same paid-lifecycle list
     * OrderService#isRefundEligible-adjacent logic uses elsewhere.
     */
    @Query(value = """
            select oi.product_id
            from order_items oi
            join orders o on o.id = oi.order_id
            where o.status in ('PAID', 'PROCESSING', 'SHIPPED', 'DELIVERED')
            group by oi.product_id
            order by sum(oi.quantity) desc
            limit :limit
            """, nativeQuery = true)
    List<UUID> findBestsellerProductIds(@Param("limit") int limit);
}

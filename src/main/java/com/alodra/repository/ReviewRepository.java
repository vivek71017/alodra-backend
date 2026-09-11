package com.alodra.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.alodra.entity.Review;

public interface ReviewRepository extends JpaRepository<Review, UUID> {
    Page<Review> findByProductId(UUID productId, Pageable pageable);
    boolean existsByUserIdAndProductId(UUID userId, UUID productId);
    Optional<Review> findByIdAndUserId(UUID id, UUID userId);
    List<Review> findByUserIdOrderByCreatedAtDesc(UUID userId);

    @Query("select avg(r.rating) from Review r where r.productId = :productId")
    Double averageRatingForProduct(@Param("productId") UUID productId);

    long countByProductId(UUID productId);

    /**
     * Phase 12: batched rating summary for a product LIST (ProductCard's ★ display),
     * as opposed to averageRatingForProduct above which is for a single product detail
     * page. One query per page of results instead of two queries per product — the
     * N+1 this avoids would otherwise scale with page size on every Shop/Home request.
     */
    @Query("""
           select r.productId as productId, avg(r.rating) as avgRating, count(r) as reviewCount
           from Review r
           where r.productId in :productIds
           group by r.productId
           """)
    List<RatingSummary> ratingSummaryForProducts(@Param("productIds") List<UUID> productIds);

    interface RatingSummary {
        UUID getProductId();
        Double getAvgRating();
        Long getReviewCount();
    }
}

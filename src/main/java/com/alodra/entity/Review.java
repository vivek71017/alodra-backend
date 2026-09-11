package com.alodra.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

import com.alodra.service.ReviewService;

@Entity
@Table(name = "reviews", uniqueConstraints = {
        @UniqueConstraint(name = "uq_review_user_product", columnNames = {"user_id", "product_id"})
})
@Getter
@Setter
@NoArgsConstructor
public class Review {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "product_id", nullable = false)
    private UUID productId;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    // Denormalized at write time so we never show a review as "Anonymous" just because
    // the reviewer's display name preference changes later — keep it simple for now.
    @Column(name = "reviewer_label", nullable = false, length = 60)
    private String reviewerLabel;

    @Column(nullable = false)
    private int rating; // 1-5, validated at the DTO layer

    @Column(length = 1000)
    private String comment;

    // Only verified purchasers can leave a review — see ReviewService.
    @Column(name = "verified_purchase", nullable = false)
    private boolean verifiedPurchase;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
    }
}

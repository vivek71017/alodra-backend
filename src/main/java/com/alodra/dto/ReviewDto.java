package com.alodra.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

import com.alodra.entity.Review;

public class ReviewDto {

    public record CreateRequest(
            @NotNull @Min(1) @Max(5) Integer rating,
            @Size(max = 1000) String comment
    ) {}

    public record Response(
            UUID id,
            String reviewerLabel,
            int rating,
            String comment,
            boolean verifiedPurchase,
            Instant createdAt
    ) {
        public static Response from(Review r) {
            return new Response(r.getId(), r.getReviewerLabel(), r.getRating(), r.getComment(),
                    r.isVerifiedPurchase(), r.getCreatedAt());
        }
    }

    public record SummaryResponse(
            double averageRating,
            long totalReviews
    ) {}
}

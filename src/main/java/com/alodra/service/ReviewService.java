package com.alodra.service;

import com.alodra.exception.ResourceNotFoundException;
import com.alodra.repository.OrderRepository;
import com.alodra.enums.OrderStatus;
import com.alodra.entity.Product;
import com.alodra.repository.ProductRepository;
import com.alodra.entity.User;
import com.alodra.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

import com.alodra.entity.Review;
import com.alodra.dto.ReviewDto;
import com.alodra.repository.ReviewRepository;

@Service
@RequiredArgsConstructor
public class ReviewService {

    private static final List<OrderStatus> PURCHASED_STATUSES =
            List.of(OrderStatus.PAID, OrderStatus.PROCESSING, OrderStatus.SHIPPED, OrderStatus.DELIVERED);

    private final ReviewRepository reviewRepository;
    private final OrderRepository orderRepository;
    private final ProductRepository productRepository;
    private final UserRepository userRepository;

    @Transactional
    public ReviewDto.Response create(UUID userId, UUID productId, ReviewDto.CreateRequest req) {
        Product product = productRepository.findById(productId)
                .filter(Product::isActive)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + productId));

        if (reviewRepository.existsByUserIdAndProductId(userId, productId)) {
            throw new IllegalArgumentException("You've already reviewed this product");
        }

        boolean verifiedPurchase = orderRepository.existsPurchaseByUserAndProduct(userId, productId, PURCHASED_STATUSES);
        // Reviews are allowed either way, but flagged so shoppers can weigh unverified
        // ones accordingly rather than silently blocking anyone who wants to comment.

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        Review review = new Review();
        review.setProductId(product.getId());
        review.setUserId(userId);
        review.setReviewerLabel(maskIdentity(user));
        review.setRating(req.rating());
        review.setComment(req.comment());
        review.setVerifiedPurchase(verifiedPurchase);

        return ReviewDto.Response.from(reviewRepository.save(review));
    }

    @Transactional(readOnly = true)
    public Page<ReviewDto.Response> listForProduct(UUID productId, Pageable pageable) {
        return reviewRepository.findByProductId(productId, pageable).map(ReviewDto.Response::from);
    }

    @Transactional(readOnly = true)
    public ReviewDto.SummaryResponse summaryForProduct(UUID productId) {
        Double avg = reviewRepository.averageRatingForProduct(productId);
        long count = reviewRepository.countByProductId(productId);
        return new ReviewDto.SummaryResponse(avg != null ? Math.round(avg * 10) / 10.0 : 0.0, count);
    }

    @Transactional
    public void delete(UUID userId, UUID reviewId) {
        Review review = reviewRepository.findByIdAndUserId(reviewId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Review not found"));
        reviewRepository.delete(review);
    }

    private String maskIdentity(User user) {
        if (user.getEmail() != null) {
            String email = user.getEmail();
            int at = email.indexOf('@');
            if (at <= 1) return "Verified buyer";
            String local = email.substring(0, at);
            String visible = local.substring(0, Math.min(2, local.length()));
            return visible + "***";
        }
        if (user.getPhone() != null) {
            String phone = user.getPhone();
            if (phone.length() < 4) return "Verified buyer";
            return "***" + phone.substring(phone.length() - 4);
        }
        return "Verified buyer";
    }
}

package com.alodra.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

import com.alodra.dto.ReviewDto;
import com.alodra.service.ReviewService;
import com.alodra.config.SecurityConfig;

@RestController
@RequestMapping("/api/v1/products/{productId}/reviews")
@RequiredArgsConstructor
public class ReviewController {

    private final ReviewService reviewService;

    // Public — reading reviews doesn't require an account.
    @GetMapping
    public Page<ReviewDto.Response> list(@PathVariable UUID productId, @PageableDefault(size = 10) Pageable pageable) {
        return reviewService.listForProduct(productId, pageable);
    }

    @GetMapping("/summary")
    public ReviewDto.SummaryResponse summary(@PathVariable UUID productId) {
        return reviewService.summaryForProduct(productId);
    }

    // Everything below requires auth — enforced by SecurityConfig's default rule since
    // this path isn't in the permitAll list except the two GETs above (see SecurityConfig).
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ReviewDto.Response create(Authentication authentication, @PathVariable UUID productId,
                                      @Valid @RequestBody ReviewDto.CreateRequest request) {
        return reviewService.create(currentUserId(authentication), productId, request);
    }

    @DeleteMapping("/{reviewId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(Authentication authentication, @PathVariable UUID productId, @PathVariable UUID reviewId) {
        reviewService.delete(currentUserId(authentication), reviewId);
    }

    private UUID currentUserId(Authentication authentication) {
        return UUID.fromString((String) authentication.getPrincipal());
    }
}

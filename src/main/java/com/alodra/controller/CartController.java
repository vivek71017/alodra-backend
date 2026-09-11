package com.alodra.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

import com.alodra.dto.CartDto;
import com.alodra.service.CartService;
import com.alodra.security.JwtAuthFilter;

@RestController
@RequestMapping("/api/v1/cart")
@RequiredArgsConstructor
public class CartController {

    private final CartService cartService;

    private static final String GUEST_HEADER = "X-Guest-Session-Id";

    @GetMapping
    public CartDto.Response get(HttpServletRequest request) {
        Identity id = resolveIdentity(request);
        return cartService.getCart(id.ownerId(), id.sessionId());
    }

    @PostMapping("/items")
    public CartDto.Response addItem(HttpServletRequest request, @Valid @RequestBody CartDto.AddItemRequest body) {
        Identity id = resolveIdentity(request);
        return cartService.addItem(id.ownerId(), id.sessionId(), body);
    }

    @PatchMapping("/items/{productId}")
    public CartDto.Response updateItem(HttpServletRequest request, @PathVariable UUID productId,
                                        @Valid @RequestBody CartDto.UpdateItemRequest body) {
        Identity id = resolveIdentity(request);
        return cartService.updateItem(id.ownerId(), id.sessionId(), productId, body);
    }

    @DeleteMapping("/items/{productId}")
    public CartDto.Response removeItem(HttpServletRequest request, @PathVariable UUID productId) {
        Identity id = resolveIdentity(request);
        return cartService.removeItem(id.ownerId(), id.sessionId(), productId);
    }

    private record Identity(UUID ownerId, String sessionId) {}

    /**
     * Authenticated requests carry a JWT resolved upstream by JwtAuthFilter into the
     * SecurityContext, so we key the cart off that principal's user id. Guests are keyed
     * off a client-generated session id sent in a header — validate/rotate this at the
     * gateway once the auth module is wired in; a missing header on a guest request is
     * rejected here rather than silently defaulting to a shared cart.
     */
    private Identity resolveIdentity(HttpServletRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof String principal
                && !"anonymousUser".equals(principal)) {
            return new Identity(UUID.fromString(principal), null);
        }
        String sessionId = request.getHeader(GUEST_HEADER);
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("Missing " + GUEST_HEADER + " header for guest cart access");
        }
        return new Identity(null, sessionId);
    }
}

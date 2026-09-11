package com.alodra.service;

import com.alodra.exception.ResourceNotFoundException;
import com.alodra.entity.Product;
import com.alodra.repository.ProductRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import com.alodra.entity.Cart;
import com.alodra.controller.CartController;
import com.alodra.dto.CartDto;
import com.alodra.entity.CartItem;
import com.alodra.repository.CartRepository;

@Service
@RequiredArgsConstructor
public class CartService {

    private final CartRepository cartRepository;
    private final ProductRepository productRepository;

    /**
     * Resolves (or creates) the cart for either a logged-in user (ownerId) or a guest
     * (sessionId, generated client-side and sent as a header — see CartController).
     * Exactly one of ownerId/sessionId is expected to be non-null per call.
     */
    @Transactional
    public Cart getOrCreateCart(UUID ownerId, String sessionId) {
        if (ownerId != null) {
            return cartRepository.findByOwnerId(ownerId).orElseGet(() -> {
                Cart cart = new Cart();
                cart.setOwnerId(ownerId);
                return cartRepository.save(cart);
            });
        }
        return cartRepository.findBySessionId(sessionId).orElseGet(() -> {
            Cart cart = new Cart();
            cart.setSessionId(sessionId);
            return cartRepository.save(cart);
        });
    }

    @Transactional
    public CartDto.Response addItem(UUID ownerId, String sessionId, CartDto.AddItemRequest req) {
        Cart cart = getOrCreateCart(ownerId, sessionId);
        Product product = productRepository.findById(req.productId())
                .filter(Product::isActive)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + req.productId()));

        var existing = cart.getItems().stream()
                .filter(i -> i.getProductId().equals(product.getId()))
                .findFirst();

        int desiredQuantity = existing.map(i -> i.getQuantity() + req.quantity()).orElse(req.quantity());
        if (desiredQuantity > product.getStockQuantity()) {
            throw new IllegalArgumentException(
                    "Only " + product.getStockQuantity() + " unit(s) of '" + product.getName() + "' left in stock");
        }

        if (existing.isPresent()) {
            existing.get().setQuantity(desiredQuantity);
        } else {
            cart.addItem(new CartItem(product.getId(), req.quantity(), product.getPrice()));
        }
        return toResponse(cartRepository.save(cart));
    }

    @Transactional
    public CartDto.Response updateItem(UUID ownerId, String sessionId, UUID productId, CartDto.UpdateItemRequest req) {
        Cart cart = getOrCreateCart(ownerId, sessionId);
        var item = cart.getItems().stream()
                .filter(i -> i.getProductId().equals(productId))
                .findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Item not in cart: " + productId));

        if (req.quantity() == 0) {
            cart.removeItem(item);
        } else {
            Product product = productRepository.findById(productId)
                    .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + productId));
            if (req.quantity() > product.getStockQuantity()) {
                throw new IllegalArgumentException(
                        "Only " + product.getStockQuantity() + " unit(s) of '" + product.getName() + "' left in stock");
            }
            item.setQuantity(req.quantity());
        }
        return toResponse(cartRepository.save(cart));
    }

    @Transactional
    public CartDto.Response removeItem(UUID ownerId, String sessionId, UUID productId) {
        Cart cart = getOrCreateCart(ownerId, sessionId);
        cart.getItems().stream()
                .filter(i -> i.getProductId().equals(productId))
                .findFirst()
                .ifPresent(cart::removeItem);
        return toResponse(cartRepository.save(cart));
    }

    @Transactional(readOnly = true)
    public CartDto.Response getCart(UUID ownerId, String sessionId) {
        return toResponse(getOrCreateCart(ownerId, sessionId));
    }

    /**
     * Called right after a guest with items in their cart logs in or verifies their
     * email. Folds the guest cart (keyed by sessionId) into the user's own cart (keyed
     * by ownerId), summing quantities for shared products and capping at live stock —
     * without this, a guest who adds items then logs in would find an empty cart.
     * No-op if there's no guest cart for that session, which is the common case.
     */
    @Transactional
    public void mergeGuestCartIntoUserCart(UUID userId, String guestSessionId) {
        if (guestSessionId == null || guestSessionId.isBlank()) return;

        cartRepository.findBySessionId(guestSessionId).ifPresent(guestCart -> {
            if (guestCart.getItems().isEmpty()) {
                cartRepository.delete(guestCart);
                return;
            }

            Cart userCart = getOrCreateCart(userId, null);

            for (CartItem guestItem : List.copyOf(guestCart.getItems())) {
                productRepository.findById(guestItem.getProductId())
                        .filter(Product::isActive)
                        .ifPresent(product -> {
                            var existing = userCart.getItems().stream()
                                    .filter(i -> i.getProductId().equals(product.getId()))
                                    .findFirst();

                            int combinedQuantity = existing.map(i -> i.getQuantity() + guestItem.getQuantity())
                                    .orElse(guestItem.getQuantity());
                            int cappedQuantity = Math.min(combinedQuantity, product.getStockQuantity());
                            if (cappedQuantity <= 0) return;

                            if (existing.isPresent()) {
                                existing.get().setQuantity(cappedQuantity);
                            } else {
                                userCart.addItem(new CartItem(product.getId(), cappedQuantity, product.getPrice()));
                            }
                        });
            }

            cartRepository.save(userCart);
            cartRepository.delete(guestCart);
        });
    }

    private CartDto.Response toResponse(Cart cart) {
        List<CartDto.ItemResponse> items = cart.getItems().stream()
                .map(item -> {
                    Product product = productRepository.findById(item.getProductId()).orElse(null);
                    BigDecimal lineTotal = item.getUnitPrice().multiply(BigDecimal.valueOf(item.getQuantity()));
                    return new CartDto.ItemResponse(
                            item.getProductId(),
                            product != null ? product.getName() : "(removed product)",
                            product != null ? product.getSlug() : null,
                            item.getQuantity(),
                            item.getUnitPrice(),
                            lineTotal
                    );
                })
                .toList();

        BigDecimal subtotal = items.stream().map(CartDto.ItemResponse::lineTotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        int totalItems = items.stream().mapToInt(CartDto.ItemResponse::quantity).sum();

        return new CartDto.Response(cart.getId(), items, totalItems, subtotal);
    }
}

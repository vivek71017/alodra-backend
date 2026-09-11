package com.alodra.service;

import com.alodra.exception.ResourceNotFoundException;
import com.alodra.entity.Product;
import com.alodra.dto.ProductDto;
import com.alodra.repository.ProductRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

import com.alodra.dto.WishlistDto;
import com.alodra.entity.WishlistItem;
import com.alodra.repository.WishlistRepository;

@Service
@RequiredArgsConstructor
public class WishlistService {

    private final WishlistRepository wishlistRepository;
    private final ProductRepository productRepository;

    @Transactional(readOnly = true)
    public WishlistDto.Response list(UUID userId) {
        List<UUID> productIds = wishlistRepository.findByUserId(userId).stream()
                .map(WishlistItem::getProductId)
                .toList();

        List<ProductDto.Response> products = productIds.stream()
                .map(productRepository::findById)
                .flatMap(java.util.Optional::stream)
                .map(ProductDto.Response::from)
                .toList();

        return new WishlistDto.Response(products);
    }

    @Transactional
    public void add(UUID userId, UUID productId) {
        if (wishlistRepository.existsByUserIdAndProductId(userId, productId)) {
            return; // already wishlisted — idempotent
        }
        Product product = productRepository.findById(productId)
                .filter(Product::isActive)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + productId));
        wishlistRepository.save(new WishlistItem(userId, product.getId()));
    }

    @Transactional
    public void remove(UUID userId, UUID productId) {
        wishlistRepository.deleteByUserIdAndProductId(userId, productId);
    }
}

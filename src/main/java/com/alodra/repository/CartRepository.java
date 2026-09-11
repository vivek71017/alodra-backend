package com.alodra.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

import com.alodra.entity.Cart;

public interface CartRepository extends JpaRepository<Cart, UUID> {
    Optional<Cart> findByOwnerId(UUID ownerId);
    Optional<Cart> findBySessionId(String sessionId);
}

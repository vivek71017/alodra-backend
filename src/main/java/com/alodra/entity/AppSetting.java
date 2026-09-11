package com.alodra.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * Deliberately a generic key-value store rather than dedicated TaxSettings/
 * ShippingSettings/PaymentSettings entities — these three are all "a handful of admin-
 * editable scalars," and a single table avoids three near-identical CRUD modules for
 * what's really one concept (runtime-configurable business rules). The `category` field
 * is just for grouping in the admin UI.
 */
@Entity
@Table(name = "app_settings")
@Getter
@Setter
@NoArgsConstructor
public class AppSetting {

    @Id
    @Column(length = 60)
    private String key;

    @Column(length = 20, nullable = false)
    private String category; // "tax" | "shipping" | "payment"

    @Column(length = 500)
    private String value;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    @PreUpdate
    void touch() {
        updatedAt = Instant.now();
    }
}

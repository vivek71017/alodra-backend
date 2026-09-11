package com.alodra.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

import com.alodra.enums.AuditAction;
import com.alodra.repository.AuditLogRepository;
import com.alodra.service.AuditLogService;
import com.alodra.enums.AuditTargetType;

/**
 * One row per sensitive admin action. Append-only by construction: nothing in this
 * codebase ever calls save() on an existing row (see AuditLogService — it only ever
 * builds and saves a brand-new AuditLog), there is no update/delete method on
 * AuditLogRepository, and no controller exposes a write path beyond the initial insert
 * that AuditLogService performs internally. @Setter exists only because Hibernate
 * needs mutable fields to populate an entity from a row — it is never called by
 * application code after construction.
 *
 * before_data / after_data are JSON strings (plain TEXT column, not jsonb — this
 * project has no existing JSONB entity-mapping convention or Jackson-Hibernate JSON
 * type library, and adding one for a single table wasn't worth a new dependency).
 * They MUST only ever be built from small, already-vetted-safe DTOs or hand-built
 * maps of specific fields — never a raw entity — see AuditLogService.log's javadoc.
 */
@Entity
@Table(name = "audit_logs")
@Getter
@Setter
@NoArgsConstructor
public class AuditLog {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "admin_user_id", nullable = false)
    private UUID adminUserId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 64)
    private AuditAction action;

    @Enumerated(EnumType.STRING)
    @Column(name = "target_type", nullable = false, length = 32)
    private AuditTargetType targetType;

    @Column(name = "target_id", length = 64)
    private String targetId;

    @Column(name = "before_data")
    private String beforeData;

    @Column(name = "after_data")
    private String afterData;

    @Column(length = 500)
    private String reason;

    @Column(name = "ip_address", length = 45)
    private String ipAddress;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
    }
}

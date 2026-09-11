package com.alodra.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.UUID;

import com.alodra.enums.AuditAction;
import com.alodra.entity.AuditLog;
import com.alodra.enums.AuditTargetType;

public interface AuditLogRepository extends JpaRepository<AuditLog, UUID> {

    @Query("""
           select a from AuditLog a
           where (cast(:action as string) is null or a.action = :action)
             and (cast(:targetType as string) is null or a.targetType = :targetType)
             and (cast(:adminUserId as string) is null or a.adminUserId = :adminUserId)
             and (:targetId is null or a.targetId = :targetId)
             and (cast(:from as timestamp) is null or a.createdAt >= :from)
             and (cast(:to as timestamp) is null or a.createdAt <= :to)
           order by a.createdAt desc
           """)
    Page<AuditLog> search(
            @Param("action") AuditAction action,
            @Param("targetType") AuditTargetType targetType,
            @Param("adminUserId") UUID adminUserId,
            @Param("targetId") String targetId,
            @Param("from") Instant from,
            @Param("to") Instant to,
            Pageable pageable
    );
}

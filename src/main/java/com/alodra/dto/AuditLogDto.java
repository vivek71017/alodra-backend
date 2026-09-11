package com.alodra.dto;

import java.time.Instant;
import java.util.UUID;

import com.alodra.enums.AuditAction;
import com.alodra.entity.AuditLog;
import com.alodra.enums.AuditTargetType;

public class AuditLogDto {

    public record Response(
            UUID id,
            UUID adminUserId,
            AuditAction action,
            AuditTargetType targetType,
            String targetId,
            String beforeData,
            String afterData,
            String reason,
            String ipAddress,
            Instant createdAt
    ) {
        public static Response from(AuditLog a) {
            return new Response(a.getId(), a.getAdminUserId(), a.getAction(), a.getTargetType(),
                    a.getTargetId(), a.getBeforeData(), a.getAfterData(), a.getReason(),
                    a.getIpAddress(), a.getCreatedAt());
        }
    }
}

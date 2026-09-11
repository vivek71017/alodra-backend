package com.alodra.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.UUID;

import com.alodra.enums.AuditAction;
import com.alodra.entity.AuditLog;
import com.alodra.repository.AuditLogRepository;
import com.alodra.enums.AuditTargetType;
import com.alodra.dto.BannerDto;
import com.alodra.dto.CategoryDto;
import com.alodra.dto.CouponDto;
import com.alodra.entity.Order;
import com.alodra.entity.Product;
import com.alodra.dto.ProductDto;
import com.alodra.config.RateLimitFilter;
import com.alodra.entity.User;
import com.alodra.controller.UserController;
import com.alodra.dto.UserDto;

/**
 * The only class in the codebase that writes an AuditLog row. Every caller (see
 * ProductService, CategoryService, CouponService, BannerService, SettingsService,
 * OrderService, UserController) is expected to call this from WITHIN its own existing
 * @Transactional business method — this class does not open a new, independent
 * transaction boundary around the audit write on purpose. That means: if this call
 * throws (see the serialization note below), the caller's whole transaction rolls back,
 * so an admin mutation can never silently commit without its audit entry also
 * committing — both happen atomically or neither does. This is deliberate, not an
 * oversight: a sensitive admin action succeeding while its own record of having
 * happened silently fails to write is exactly the failure mode an audit system exists
 * to prevent.
 *
 * IMPORTANT — the "before"/"after" parameters passed by every caller MUST be one of:
 *   (a) an existing "safe to expose externally" response DTO this codebase already
 *       returns from its own admin APIs (ProductDto.Response, CategoryDto.Response,
 *       CouponDto.Response, BannerDto.Response, UserDto.CustomerResponse), or
 *   (b) a small hand-built Map/record containing only the specific fields that changed
 *       (e.g. {"status": "SHIPPED"} for an order status change).
 * NEVER a raw JPA entity (User, Order, Product, ...) — several of those entities carry
 * fields (password_hash, otp_hash, reset_token_hash, refresh token internals) that must
 * never leave the application, and Jackson would happily serialize all of them with no
 * warning if handed the entity directly. This class has no way to enforce that at
 * compile time; it is enforced by every call site in this codebase using (a) or (b)
 * exclusively — reviewed as part of this phase, see the Phase 1 report.
 */
@Service
@RequiredArgsConstructor
public class AuditLogService {

    private final AuditLogRepository auditLogRepository;
    private final ObjectMapper objectMapper;

    @Value("${app.security.trust-forwarded-headers:false}")
    private boolean trustForwardedHeaders;

    @Transactional
    public void log(UUID adminUserId, AuditAction action, AuditTargetType targetType, String targetId,
                     Object before, Object after) {
        AuditLog entry = new AuditLog();
        entry.setAdminUserId(adminUserId);
        entry.setAction(action);
        entry.setTargetType(targetType);
        entry.setTargetId(targetId);
        entry.setBeforeData(serialize(before));
        entry.setAfterData(serialize(after));
        entry.setIpAddress(currentRequestIp());
        auditLogRepository.save(entry);
    }

    /**
     * Deliberately does NOT catch-and-continue on a serialization failure — see this
     * class's javadoc. A before/after payload that can't be serialized means we'd
     * otherwise be about to write an audit record with silently missing/wrong
     * before-after state, which defeats the point of the audit trail. Propagating this
     * (wrapped, since Jackson's exception is checked and every caller's method
     * signature shouldn't have to declare it) rolls back the caller's whole
     * transaction — the admin action fails outright rather than "succeeding" with a
     * broken audit trail.
     */
    private String serialize(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize audit log payload", e);
        }
    }

    /**
     * Best-effort only — unlike serialization above, a missing IP is missing optional
     * metadata, not a correctness problem with what was actually changed, so this fails
     * soft (returns null) rather than aborting the admin action. Honors the same
     * trust-forwarded-headers gate as RateLimitFilter (duplicated here rather than
     * extracted into a shared utility, to avoid touching RateLimitFilter — a working,
     * already-tested, security-sensitive file — for a change unrelated to rate
     * limiting; worth factoring out in a later cleanup pass if this duplication grows).
     */
    private String currentRequestIp() {
        try {
            var attrs = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
            if (attrs == null) {
                return null;
            }
            HttpServletRequest request = attrs.getRequest();
            if (trustForwardedHeaders) {
                String forwarded = request.getHeader("X-Forwarded-For");
                if (forwarded != null && !forwarded.isBlank()) {
                    return forwarded.split(",")[0].trim();
                }
            }
            return request.getRemoteAddr();
        } catch (Exception e) {
            return null;
        }
    }
}

package com.alodra.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

import com.alodra.service.JwtService;
import com.alodra.repository.RefreshTokenRepository;
import com.alodra.service.UserAdminService;
import com.alodra.dto.UserDto;
import com.alodra.repository.UserRepository;

@RestController
@RequestMapping("/api/v1/admin/customers")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class UserController {

    private final UserAdminService userAdminService;

    /**
     * q matches email, phone, or exact customer id — see UserRepository#search's
     * javadoc for what it does and deliberately does not support (no name field
     * exists; "phone verified" isn't a distinct state in this system).
     */
    @GetMapping
    public Page<UserDto.CustomerResponse> list(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(required = false) Boolean emailVerified,
            @PageableDefault(size = 20) Pageable pageable
    ) {
        return userAdminService.search(q, enabled, emailVerified, pageable);
    }

    @GetMapping("/{id}")
    public UserDto.CustomerDetailResponse detail(@PathVariable UUID id) {
        return userAdminService.detail(id);
    }

    /** Disabling blocks future logins immediately; it does not revoke an already-issued
     *  access token (those expire on their own in 15 minutes — see JwtService). */
    @PatchMapping("/{id}/enabled")
    public UserDto.CustomerResponse setEnabled(Authentication authentication, @PathVariable UUID id,
                                                @RequestParam boolean enabled) {
        return userAdminService.setEnabled(id, enabled, adminId(authentication));
    }

    /**
     * See RefreshTokenRepository#revokeAllForUser's javadoc for the precise, honest
     * guarantee this provides (revokes refresh sessions; does not retroactively kill an
     * already-issued short-lived access token).
     */
    @PostMapping("/{id}/force-logout")
    public Map<String, Object> forceLogout(Authentication authentication, @PathVariable UUID id) {
        int revoked = userAdminService.forceLogout(id, adminId(authentication));
        return Map.of(
                "sessionsRevoked", revoked,
                "message", revoked > 0
                        ? "Revoked " + revoked + " active session(s). Already-issued access tokens will still expire naturally within 15 minutes."
                        : "No active sessions to revoke."
        );
    }

    /**
     * Triggers the existing self-service forgot-password email flow for this customer.
     * The admin never sees a password or a reset token — only whether the trigger
     * succeeded. 400s with a clear message for a phone-only account (no password to
     * reset in the first place) rather than silently doing nothing.
     */
    @PostMapping("/{id}/password-reset")
    public Map<String, String> triggerPasswordReset(Authentication authentication, @PathVariable UUID id) {
        userAdminService.triggerPasswordReset(id, adminId(authentication));
        return Map.of("message", "Password reset email sent.");
    }

    private UUID adminId(Authentication authentication) {
        return UUID.fromString((String) authentication.getPrincipal());
    }
}

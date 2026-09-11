package com.alodra.service;

import com.alodra.service.SettingsService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

import com.alodra.dto.AuthDto;
import com.alodra.config.RateLimitFilter;
import com.alodra.controller.SettingsController;

/**
 * Phase 8: admin-controlled authentication-method toggles. Reuses the existing generic
 * app_settings / SettingsService system (same as tax/shipping/payment/inventory settings)
 * rather than a new settings table or endpoint — SettingsController's existing
 * GET /api/v1/admin/settings/{category} and PUT /api/v1/admin/settings/{key} already
 * work for these four keys with zero backend changes; only SettingsService.DEFAULTS
 * needed a new "auth" category added (see that class).
 *
 * Default/migration behavior (all four keys default to "true" if never explicitly set)
 * is a deliberate backward-compatibility decision: this codebase already has real users
 * signed up via email+password AND phone+OTP before Phase 8 existed. Defaulting any of
 * those to "off" the moment this deploys would lock out existing users the instant the
 * setting is introduced, before an admin ever gets a chance to configure anything — see
 * the Phase 8 report for the full reasoning. Google defaults to "true" per the explicit
 * Phase 8 requirement (enabled from day one).
 */
@Service
@RequiredArgsConstructor
public class AuthSettingsService {

    private static final String CATEGORY = "auth";
    static final String GOOGLE_KEY = "auth.google_enabled";
    static final String EMAIL_PASSWORD_KEY = "auth.email_password_enabled";
    static final String EMAIL_OTP_KEY = "auth.email_otp_enabled";
    static final String PHONE_OTP_KEY = "auth.phone_otp_enabled";

    private final SettingsService settingsService;

    @Transactional(readOnly = true)
    public boolean isGoogleEnabled() {
        return isEnabled(GOOGLE_KEY);
    }

    @Transactional(readOnly = true)
    public boolean isEmailPasswordEnabled() {
        return isEnabled(EMAIL_PASSWORD_KEY);
    }

    @Transactional(readOnly = true)
    public boolean isEmailOtpEnabled() {
        return isEnabled(EMAIL_OTP_KEY);
    }

    @Transactional(readOnly = true)
    public boolean isPhoneOtpEnabled() {
        return isEnabled(PHONE_OTP_KEY);
    }

    /** Backs the public GET /api/v1/auth/methods endpoint — the ONLY thing about
     *  authentication settings ever exposed to an unauthenticated client. Just the four
     *  booleans; nothing else from app_settings is reachable through this path. */
    @Transactional(readOnly = true)
    public AuthDto.AuthMethodsResponse publicMethods() {
        Map<String, String> values = settingsService.getByCategory(CATEGORY);
        return new AuthDto.AuthMethodsResponse(
                asBoolean(values.get(GOOGLE_KEY)),
                asBoolean(values.get(EMAIL_PASSWORD_KEY)),
                asBoolean(values.get(EMAIL_OTP_KEY)),
                asBoolean(values.get(PHONE_OTP_KEY))
        );
    }

    private boolean isEnabled(String key) {
        return asBoolean(settingsService.getByCategory(CATEGORY).get(key));
    }

    private boolean asBoolean(String raw) {
        // Fails OPEN (treated as enabled) for anything except the literal string
        // "false" — missing/blank/malformed all resolve to enabled, matching
        // SettingsService's DEFAULTS for these four keys ("true") rather than an
        // authentication entry point going unreachable because of a bad setting value.
        // This is the same defensive-default spirit as
        // InventoryService#getLowStockThreshold's fallback and RateLimitFilter's
        // fail-open-on-Redis-outage — safe here specifically because these four keys
        // are only ever writable by an authenticated ADMIN (SettingsController), never
        // attacker-controlled input, so failing open costs availability at worst, never
        // security.
        return !"false".equalsIgnoreCase(raw == null ? null : raw.trim());
    }
}

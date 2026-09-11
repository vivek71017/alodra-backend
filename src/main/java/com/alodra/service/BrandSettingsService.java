package com.alodra.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Set;

import com.alodra.dto.SettingsDto;

/**
 * Phase 11: backs the public GET /api/v1/settings/public endpoint. Mirrors
 * AuthSettingsService's pattern from Phase 8 — a small, explicit whitelist of keys is
 * the ONLY thing about app_settings ever reachable without admin auth. Reuses
 * SettingsService.getByKeys rather than exposing getByCategory (which would leak every
 * key in "shipping", including anything added there later) to a public caller.
 */
@Service
@RequiredArgsConstructor
public class BrandSettingsService {

    private static final Set<String> PUBLIC_KEYS = Set.of(
            "brand.name", "brand.tagline", "brand.description", "brand.logo_url",
            "brand.social_instagram", "brand.social_facebook", "brand.social_pinterest",
            "contact.support_email", "contact.support_phone", "contact.address", "contact.hours",
            "homepage.promo_message",
            "shipping.free_above"
    );

    private final SettingsService settingsService;

    @Transactional(readOnly = true)
    public SettingsDto.PublicResponse publicSettings() {
        Map<String, String> v = settingsService.getByKeys(PUBLIC_KEYS);
        return new SettingsDto.PublicResponse(
                v.get("brand.name"),
                v.get("brand.tagline"),
                v.get("brand.description"),
                blankToNull(v.get("brand.logo_url")),
                blankToNull(v.get("brand.social_instagram")),
                blankToNull(v.get("brand.social_facebook")),
                blankToNull(v.get("brand.social_pinterest")),
                blankToNull(v.get("contact.support_email")),
                blankToNull(v.get("contact.support_phone")),
                blankToNull(v.get("contact.address")),
                blankToNull(v.get("contact.hours")),
                blankToNull(v.get("homepage.promo_message")),
                parseAmount(v.get("shipping.free_above"))
        );
    }

    private String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s;
    }

    private BigDecimal parseAmount(String raw) {
        // Fails safe (null, not an exception) on a malformed value — same defensive
        // stance as AuthSettingsService#asBoolean; this setting is only ever
        // admin-writable, but a stray non-numeric value should degrade the "free
        // shipping over ₹X" banner gracefully, not 500 the whole public endpoint.
        try {
            return raw == null ? null : new BigDecimal(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}

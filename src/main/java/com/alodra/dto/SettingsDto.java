package com.alodra.dto;

import com.alodra.service.BrandSettingsService;

public class SettingsDto {

    /**
     * Everything the storefront (Header/Footer/HomePage) needs from app_settings,
     * and nothing else — no tax/payment/inventory/auth-secret-shaped values ever
     * reach this record. See BrandSettingsService for the exact key whitelist this
     * is built from.
     */
    public record PublicResponse(
            String brandName,
            String tagline,
            String description,
            String logoUrl,
            String socialInstagram,
            String socialFacebook,
            String socialPinterest,
            String supportEmail,
            String supportPhone,
            String address,
            String hours,
            String promoMessage,
            java.math.BigDecimal freeShippingThreshold
    ) {}
}

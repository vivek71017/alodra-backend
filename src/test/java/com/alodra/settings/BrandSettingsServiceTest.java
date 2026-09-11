package com.alodra.settings;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.alodra.service.BrandSettingsService;
import com.alodra.dto.SettingsDto;
import com.alodra.service.SettingsService;

@ExtendWith(MockitoExtension.class)
class BrandSettingsServiceTest {

    @Mock
    private SettingsService settingsService;

    @InjectMocks
    private BrandSettingsService brandSettingsService;

    @Test
    void assemblesThePublicResponseFromOnlyTheWhitelistedKeys() {
        when(settingsService.getByKeys(anySet())).thenReturn(Map.ofEntries(
                Map.entry("brand.name", "Alodra"),
                Map.entry("brand.tagline", "Skincare, one active at a time."),
                Map.entry("brand.description", "desc"),
                Map.entry("brand.logo_url", "https://cdn/logo.png"),
                Map.entry("contact.support_email", "hello@alodra.test"),
                Map.entry("shipping.free_above", "999.00")
        ));

        SettingsDto.PublicResponse result = brandSettingsService.publicSettings();

        assertThat(result.brandName()).isEqualTo("Alodra");
        assertThat(result.logoUrl()).isEqualTo("https://cdn/logo.png");
        assertThat(result.supportEmail()).isEqualTo("hello@alodra.test");
        assertThat(result.freeShippingThreshold()).isEqualByComparingTo(new BigDecimal("999.00"));
    }

    @Test
    void neverRequestsSecretOrPaymentOrTaxCategoryKeys() {
        // Regression test for "do not expose private settings through public APIs" —
        // pins the exact key whitelist BrandSettingsService is allowed to ask
        // SettingsService for, so a future edit that widens it to e.g. "payment.*" or
        // "auth.*" fails this test instead of silently shipping.
        when(settingsService.getByKeys(anySet())).thenReturn(Map.of());

        brandSettingsService.publicSettings();

        var captor = org.mockito.ArgumentCaptor.forClass(Set.class);
        verify(settingsService).getByKeys(captor.capture());
        @SuppressWarnings("unchecked")
        Set<String> requestedKeys = captor.getValue();

        assertThat(requestedKeys).allMatch(key ->
                key.startsWith("brand.") || key.startsWith("contact.")
                        || key.equals("homepage.promo_message") || key.equals("shipping.free_above"));
        assertThat(requestedKeys).noneMatch(key ->
                key.startsWith("payment.") || key.startsWith("tax.") || key.startsWith("auth."));
    }

    @Test
    void blankOptionalValuesBecomeNullRatherThanEmptyStrings() {
        when(settingsService.getByKeys(anySet())).thenReturn(Map.of(
                "brand.name", "Alodra",
                "brand.logo_url", "",
                "contact.support_email", "   "
        ));

        SettingsDto.PublicResponse result = brandSettingsService.publicSettings();

        assertThat(result.logoUrl()).isNull();
        assertThat(result.supportEmail()).isNull();
    }

    @Test
    void malformedFreeShippingThresholdDegradesToNullInsteadOfThrowing() {
        when(settingsService.getByKeys(anySet())).thenReturn(Map.of(
                "brand.name", "Alodra",
                "shipping.free_above", "not-a-number"
        ));

        SettingsDto.PublicResponse result = brandSettingsService.publicSettings();

        assertThat(result.freeShippingThreshold()).isNull();
    }
}

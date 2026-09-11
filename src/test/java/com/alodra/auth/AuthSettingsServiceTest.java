package com.alodra.auth;

import com.alodra.service.SettingsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.alodra.dto.AuthDto;
import com.alodra.service.AuthSettingsService;

@ExtendWith(MockitoExtension.class)
class AuthSettingsServiceTest {

    @Mock private SettingsService settingsService;
    @InjectMocks private AuthSettingsService authSettingsService;

    private final Map<String, String> values = new HashMap<>();

    @BeforeEach
    void setUp() {
        when(settingsService.getByCategory("auth")).thenReturn(values);
    }

    @Test
    void allFourMethodsDefaultToEnabledWhenNoSettingIsPresent() {
        // Empty map — simulates SettingsService.getByCategory returning only its
        // DEFAULTS (all "true") because no admin has ever touched these keys. This is
        // the exact scenario a fresh Phase 8 deploy sees for existing installs.
        assertThat(authSettingsService.isGoogleEnabled()).isTrue();
        assertThat(authSettingsService.isEmailPasswordEnabled()).isTrue();
        assertThat(authSettingsService.isEmailOtpEnabled()).isTrue();
        assertThat(authSettingsService.isPhoneOtpEnabled()).isTrue();
    }

    @Test
    void explicitFalseDisablesTheMethod() {
        values.put("auth.phone_otp_enabled", "false");
        assertThat(authSettingsService.isPhoneOtpEnabled()).isFalse();
        // Unrelated methods stay unaffected.
        assertThat(authSettingsService.isGoogleEnabled()).isTrue();
    }

    @Test
    void explicitTrueKeepsTheMethodEnabled() {
        values.put("auth.google_enabled", "true");
        assertThat(authSettingsService.isGoogleEnabled()).isTrue();
    }

    @Test
    void publicMethodsReflectsAllFourFlagsTogether() {
        values.put("auth.google_enabled", "true");
        values.put("auth.email_password_enabled", "false");
        values.put("auth.email_otp_enabled", "false");
        values.put("auth.phone_otp_enabled", "true");

        AuthDto.AuthMethodsResponse result = authSettingsService.publicMethods();

        assertThat(result.google()).isTrue();
        assertThat(result.emailPassword()).isFalse();
        assertThat(result.emailOtp()).isFalse();
        assertThat(result.phoneOtp()).isTrue();
    }
}

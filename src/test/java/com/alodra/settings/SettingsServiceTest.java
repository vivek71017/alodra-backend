package com.alodra.settings;

import com.alodra.enums.AuditAction;
import com.alodra.service.AuditLogService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.alodra.entity.AppSetting;
import com.alodra.repository.AppSettingRepository;
import com.alodra.service.SettingsService;

@ExtendWith(MockitoExtension.class)
class SettingsServiceTest {

    @Mock
    private AppSettingRepository settingRepository;

    @Mock
    private AuditLogService auditLogService;

    @InjectMocks
    private SettingsService settingsService;

    // --- Phase 11.1: secrets must never be storable through this generic mechanism ---

    @Test
    void rejectsAKeyNamedLikeAJwtSecret() {
        assertThatThrownBy(() -> settingsService.set("jwt.secret", "whatever", UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("secret-shaped");
        verifyNoInteractions(settingRepository);
        verifyNoInteractions(auditLogService);
    }

    @Test
    void rejectsAKeyNamedLikeARazorpaySecret() {
        assertThatThrownBy(() -> settingsService.set("razorpay.key_secret", "whatever", UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsAKeyNamedLikeAPassword() {
        assertThatThrownBy(() -> settingsService.set("smtp.password", "whatever", UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsAKeyNamedLikeAnOAuthClientSecret() {
        assertThatThrownBy(() -> settingsService.set("google.client_secret", "whatever", UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void isCaseInsensitiveAboutSecretShapedKeys() {
        assertThatThrownBy(() -> settingsService.set("BRAND.SECRET_CODE", "whatever", UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void ordinaryBusinessKeysAreUnaffectedByTheSecretGuard() {
        AppSetting existing = new AppSetting();
        existing.setKey("brand.name");
        existing.setCategory("brand");
        existing.setValue("Old Name");
        when(settingRepository.findById("brand.name")).thenReturn(Optional.of(existing));

        settingsService.set("brand.name", "Alodra", UUID.randomUUID());

        verify(settingRepository).save(any(AppSetting.class));
    }

    // --- Pre-existing behavior, still covered ---

    @Test
    void settingChangeIsAudited() {
        UUID adminId = UUID.randomUUID();
        when(settingRepository.findById("shipping.free_above")).thenReturn(Optional.empty());

        settingsService.set("shipping.free_above", "999", adminId);

        ArgumentCaptor<AuditAction> actionCaptor = ArgumentCaptor.forClass(AuditAction.class);
        verify(auditLogService).log(org.mockito.ArgumentMatchers.eq(adminId), actionCaptor.capture(),
                any(), any(), any(), any());
        assertThat(actionCaptor.getValue()).isEqualTo(AuditAction.SETTINGS_CHANGED);
    }

    @Test
    void settingChangeWithNoAdminIdIsNotAudited() {
        // Internal/system callers (none currently exist, but the null-adminId branch
        // is real code) must not produce a spurious audit entry with no actor.
        when(settingRepository.findById("shipping.free_above")).thenReturn(Optional.empty());

        settingsService.set("shipping.free_above", "999");

        verifyNoInteractions(auditLogService);
    }

    @Test
    void getByKeysReturnsDefaultsForKeysNeverExplicitlySet() {
        when(settingRepository.findAllById(Set.of("brand.name"))).thenReturn(java.util.List.of());

        Map<String, String> result = settingsService.getByKeys(Set.of("brand.name"));

        assertThat(result.get("brand.name")).isEqualTo("Alodra");
    }

    @Test
    void getByKeysPrefersAnExplicitlyStoredValueOverTheDefault() {
        AppSetting stored = new AppSetting();
        stored.setKey("brand.name");
        stored.setCategory("brand");
        stored.setValue("Custom Brand");
        when(settingRepository.findAllById(Set.of("brand.name"))).thenReturn(java.util.List.of(stored));

        Map<String, String> result = settingsService.getByKeys(Set.of("brand.name"));

        assertThat(result.get("brand.name")).isEqualTo("Custom Brand");
    }

    @Test
    void getByKeysSilentlyOmitsAnUnknownKeyRatherThanErroring() {
        when(settingRepository.findAllById(Set.of("not.a.real.key"))).thenReturn(java.util.List.of());

        Map<String, String> result = settingsService.getByKeys(Set.of("not.a.real.key"));

        assertThat(result).doesNotContainKey("not.a.real.key");
    }
}

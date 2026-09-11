package com.alodra.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.alodra.service.BrandSettingsService;
import com.alodra.config.SecurityConfig;
import com.alodra.dto.SettingsDto;

/**
 * Phase 11: the storefront's one read path into app_settings. Deliberately a separate
 * controller from the admin-only SettingsController (which carries a class-level
 * @PreAuthorize("hasRole('ADMIN')")) rather than a permitAll override on one method of
 * that class — keeping "everything in this controller requires admin" true without
 * exception is easier to reason about than an annotation override buried in a big
 * admin controller. See SecurityConfig for the matching permitAll matcher this needs.
 */
@RestController
@RequiredArgsConstructor
public class PublicSettingsController {

    private final BrandSettingsService brandSettingsService;

    @GetMapping("/api/v1/settings/public")
    public SettingsDto.PublicResponse publicSettings() {
        return brandSettingsService.publicSettings();
    }
}

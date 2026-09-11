package com.alodra.controller;

import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

import com.alodra.service.SettingsService;

@RestController
@RequestMapping("/api/v1/admin/settings")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class SettingsController {

    private final SettingsService settingsService;

    public record SetValueRequest(@NotBlank String value) {}

    @GetMapping("/{category}")
    public Map<String, String> getByCategory(@PathVariable String category) {
        return settingsService.getByCategory(category);
    }

    @PutMapping("/{key}")
    public void set(Authentication authentication, @PathVariable String key,
                     @org.springframework.web.bind.annotation.RequestBody SetValueRequest request) {
        settingsService.set(key, request.value(), UUID.fromString((String) authentication.getPrincipal()));
    }
}

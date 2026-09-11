package com.alodra.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.UUID;

import com.alodra.dto.UserDto;
import com.alodra.service.UserProfileService;

@RestController
@RequestMapping("/api/v1/users")
@RequiredArgsConstructor
public class UserProfileController {

    private final UserProfileService userProfileService;

    @GetMapping("/me")
    public UserDto.ProfileResponse getMyProfile(Authentication authentication) {
        UUID userId = UUID.fromString((String) authentication.getPrincipal());
        return userProfileService.getMyProfile(userId);
    }
    @PutMapping("/me")
    public UserDto.ProfileResponse updateMyProfile(
            Authentication authentication,
            @Valid @RequestBody UserDto.UpdateProfileRequest request
    ) {
        UUID userId = UUID.fromString((String) authentication.getPrincipal());

        return userProfileService.updateMyProfile(userId, request);
    }
}

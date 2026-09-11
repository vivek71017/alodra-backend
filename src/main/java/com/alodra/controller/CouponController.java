package com.alodra.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

import com.alodra.dto.CouponDto;
import com.alodra.service.CouponService;
import com.alodra.config.SecurityConfig;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class CouponController {

    private final CouponService couponService;

    // Authenticated (falls under anyRequest().authenticated() — not in SecurityConfig's
    // permitAll list) so at minimum a logged-in shopper is checking this, not a script
    // hammering the endpoint anonymously to brute-force valid codes.
    @PostMapping("/coupons/validate")
    public CouponDto.ValidateResponse validate(@Valid @RequestBody CouponDto.ValidateRequest request) {
        return couponService.validateAndPreview(request);
    }

    @PostMapping("/admin/coupons")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public CouponDto.Response create(Authentication authentication, @Valid @RequestBody CouponDto.CreateRequest request) {
        return couponService.create(request, adminId(authentication));
    }

    @GetMapping("/admin/coupons")
    @PreAuthorize("hasRole('ADMIN')")
    public Page<CouponDto.Response> list(@PageableDefault(size = 20) Pageable pageable) {
        return couponService.list(pageable);
    }

    @PatchMapping("/admin/coupons/{id}/active")
    @PreAuthorize("hasRole('ADMIN')")
    public CouponDto.Response setActive(Authentication authentication, @PathVariable UUID id, @RequestParam boolean active) {
        return couponService.setActive(id, active, adminId(authentication));
    }

    private UUID adminId(Authentication authentication) {
        return UUID.fromString((String) authentication.getPrincipal());
    }
}

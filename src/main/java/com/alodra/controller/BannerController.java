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
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.UUID;

import com.alodra.dto.BannerDto;
import com.alodra.service.BannerService;
import com.alodra.service.ImageUploadService;

@RestController
@RequiredArgsConstructor
public class BannerController {

    private final BannerService bannerService;
    private final com.alodra.service.ImageUploadService imageUploadService;

    // Public — homepage reads active banners with no auth.
    @GetMapping("/api/v1/banners")
    public List<BannerDto.Response> listActive() {
        return bannerService.listActive();
    }

    @GetMapping("/api/v1/admin/banners")
    @PreAuthorize("hasRole('ADMIN')")
    public Page<BannerDto.Response> adminList(@PageableDefault(size = 20) Pageable pageable) {
        return bannerService.adminList(pageable);
    }

    @PostMapping("/api/v1/admin/banners")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public BannerDto.Response create(Authentication authentication, @Valid @RequestBody BannerDto.Request request) {
        return bannerService.create(request, adminId(authentication));
    }

    @PutMapping("/api/v1/admin/banners/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public BannerDto.Response update(Authentication authentication, @PathVariable UUID id,
                                      @Valid @RequestBody BannerDto.Request request) {
        return bannerService.update(id, request, adminId(authentication));
    }

    /** Mirrors ProductController#uploadImage — uploads via the shared ImageUploadService
     *  and updates this banner's imageUrl in one call. A banner can be created before its
     *  image is uploaded (see V23__banner_image_nullable.sql); this is the second step. */
    @PostMapping(value = "/api/v1/admin/banners/{id}/image", consumes = "multipart/form-data")
    @PreAuthorize("hasRole('ADMIN')")
    public BannerDto.Response uploadImage(@PathVariable UUID id, @RequestParam("file") MultipartFile file) {
        String url = imageUploadService.upload("banners", id.toString(), file);
        return bannerService.setImageUrl(id, url);
    }

    @DeleteMapping("/api/v1/admin/banners/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('ADMIN')")
    public void delete(Authentication authentication, @PathVariable UUID id) {
        bannerService.delete(id, adminId(authentication));
    }

    private UUID adminId(Authentication authentication) {
        return UUID.fromString((String) authentication.getPrincipal());
    }
}

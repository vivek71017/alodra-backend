package com.alodra.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import com.alodra.dto.CategoryDto;
import com.alodra.service.CategoryService;
import com.alodra.service.ImageUploadService;

@RestController
@RequiredArgsConstructor
public class CategoryController {

    private final CategoryService categoryService;
    private final com.alodra.service.ImageUploadService imageUploadService;

    @GetMapping("/api/v1/categories")
    public List<CategoryDto.Response> listActive() {
        return categoryService.listActive();
    }

    @GetMapping("/api/v1/categories/{slug}")
    public CategoryDto.Response getBySlug(@PathVariable String slug) {
        return categoryService.getBySlug(slug);
    }

    @GetMapping("/api/v1/admin/categories")
    @PreAuthorize("hasRole('ADMIN')")
    public Page<CategoryDto.AdminResponse> adminList(@PageableDefault(size = 50) Pageable pageable) {
        return categoryService.adminList(pageable);
    }

    @PostMapping("/api/v1/admin/categories")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<CategoryDto.Response> create(Authentication authentication,
                                                         @Valid @RequestBody CategoryDto.CreateRequest request) {
        CategoryDto.Response created = categoryService.create(request, adminId(authentication));
        return ResponseEntity.created(URI.create("/api/v1/categories/" + created.slug())).body(created);
    }

    @PutMapping("/api/v1/admin/categories/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public CategoryDto.Response update(Authentication authentication, @PathVariable UUID id,
                                        @Valid @RequestBody CategoryDto.UpdateRequest request) {
        return categoryService.update(id, request, adminId(authentication));
    }

    /** Mirrors ProductController#uploadImage — uploads via the shared ImageUploadService
     *  and updates this category's imageUrl in one call. Requires R2_BUCKET (and real
     *  AWS credentials) to be configured. */
    @PostMapping(value = "/api/v1/admin/categories/{id}/image", consumes = "multipart/form-data")
    @PreAuthorize("hasRole('ADMIN')")
    public CategoryDto.Response uploadImage(@PathVariable UUID id, @RequestParam("file") MultipartFile file) {
        String url = imageUploadService.upload("categories", id.toString(), file);
        return categoryService.setImageUrl(id, url);
    }

    private UUID adminId(Authentication authentication) {
        return UUID.fromString((String) authentication.getPrincipal());
    }
}

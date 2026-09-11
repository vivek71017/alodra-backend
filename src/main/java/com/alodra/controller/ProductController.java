package com.alodra.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.net.URI;
import java.util.UUID;

import com.alodra.service.ImageUploadService;
import com.alodra.dto.ProductDto;
import com.alodra.service.ProductImageService;
import com.alodra.repository.ProductRepository;
import com.alodra.service.ProductService;
import com.alodra.config.R2Config;
import com.alodra.config.SecurityConfig;

@RestController
@RequestMapping("/api/v1/products")
@RequiredArgsConstructor
public class ProductController {

    private final ProductService productService;
    private final ProductImageService productImageService;

    /**
     * Phase 12: sort=... maps to a whitelisted Sort, never anything client-supplied
     * passed straight into a Sort/order-by — that would be an injection surface (an
     * arbitrary "sort by" property/direction string reaching JPA). "recommended" (the
     * default) leaves Pageable's Sort unset, so the query falls back to its natural
     * order — same behavior as before this phase for anyone not passing ?sort at all.
     * "bestselling" is deliberately NOT a sort option here — see ProductRepository
     * #findBestsellerProductIds's javadoc for why that's a badge, not a sort order.
     */
    private Sort resolveSort(String sort) {
        if (sort == null) return Sort.unsorted();
        return switch (sort) {
            case "newest" -> Sort.by(Sort.Direction.DESC, "createdAt");
            case "price_asc" -> Sort.by(Sort.Direction.ASC, "price");
            case "price_desc" -> Sort.by(Sort.Direction.DESC, "price");
            default -> Sort.unsorted(); // "recommended" and any unrecognized value
        };
    }

    // Public: catalog browsing, filtering by category/price range, search, and sort —
    // no auth required.
    @GetMapping
    public Page<ProductDto.Response> list(
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) BigDecimal minPrice,
            @RequestParam(required = false) BigDecimal maxPrice,
            @RequestParam(required = false) String sort,
            @PageableDefault(size = 20) Pageable pageable
    ) {
        Sort resolvedSort = resolveSort(sort);
        Pageable sortedPageable = resolvedSort.isSorted()
                ? org.springframework.data.domain.PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), resolvedSort)
                : pageable;
        return productService.list(category, q, minPrice, maxPrice, sortedPageable);
    }

    @GetMapping("/{slug}")
    public ProductDto.Response getBySlug(@PathVariable String slug) {
        return productService.getBySlug(slug);
    }

    // Admin-only writes — enforced both by RBAC and by SecurityConfig's matcher rules.
    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<ProductDto.Response> create(Authentication authentication,
                                                        @Valid @RequestBody ProductDto.CreateRequest request) {
        ProductDto.Response created = productService.create(request, adminId(authentication));
        return ResponseEntity.created(URI.create("/api/v1/products/" + created.slug())).body(created);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public ProductDto.Response update(Authentication authentication, @PathVariable UUID id,
                                       @Valid @RequestBody ProductDto.UpdateRequest request) {
        return productService.update(id, request, adminId(authentication));
    }

    @ResponseStatus(HttpStatus.NO_CONTENT)
    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public void deactivate(Authentication authentication, @PathVariable UUID id) {
        productService.setActive(id, false, adminId(authentication));
    }

    @PostMapping("/{id}/reactivate")
    @PreAuthorize("hasRole('ADMIN')")
    public ProductDto.Response reactivate(Authentication authentication, @PathVariable UUID id) {
        return productService.setActive(id, true, adminId(authentication));
    }

    /**
     * Uploads a product image to Cloudflare R2 and updates the product's imageUrl in
     * one call. Requires R2_ACCOUNT_ID/R2_ACCESS_KEY_ID/R2_SECRET_ACCESS_KEY/R2_BUCKET/
     * R2_PUBLIC_BASE_URL to be configured — see ProductImageService and R2Config, and
     * ImageUploadService for the validation rules (JPEG/PNG/WEBP, 5MB max).
     * Not audited this phase — image uploads aren't in the master spec's audit-event
     * list, and this phase is scoped to exactly the events specified there.
     */
    @PostMapping(value = "/{id}/image", consumes = "multipart/form-data")
    @PreAuthorize("hasRole('ADMIN')")
    public ProductDto.Response uploadImage(@PathVariable UUID id, @RequestParam("file") MultipartFile file) {
        String url = productImageService.upload(id, file);
        return productService.setImageUrl(id, url);
    }

    // Admin catalog view — includes inactive products the public /products list hides.
    @GetMapping("/admin/all")
    @PreAuthorize("hasRole('ADMIN')")
    public Page<ProductDto.Response> adminList(@PageableDefault(size = 20) Pageable pageable) {
        return productService.adminList(pageable);
    }

    private UUID adminId(Authentication authentication) {
        return UUID.fromString((String) authentication.getPrincipal());
    }
}

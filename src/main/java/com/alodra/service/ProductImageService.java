package com.alodra.service;

import com.alodra.service.ImageUploadService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.UUID;

import com.alodra.controller.ProductController;

/**
 * Thin, product-specific wrapper around the shared ImageUploadService (same R2
 * validation/upload/URL logic categories and banners now also use — see that class).
 * Kept as its own class/method signature so ProductController's existing call site
 * (and ProductServiceTest, if it ever mocks this) doesn't need to change.
 */
@Service
@RequiredArgsConstructor
public class ProductImageService {

    private final ImageUploadService imageUploadService;

    public String upload(UUID productId, MultipartFile file) {
        return imageUploadService.upload("products", productId.toString(), file);
    }
}

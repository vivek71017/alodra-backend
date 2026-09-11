package com.alodra.service;

import com.alodra.enums.AuditAction;
import com.alodra.service.AuditLogService;
import com.alodra.enums.AuditTargetType;
import com.alodra.exception.ResourceNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.text.Normalizer;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import com.alodra.entity.Category;
import com.alodra.dto.CategoryDto;
import com.alodra.repository.CategoryRepository;
import com.alodra.repository.ProductRepository;

@Service
@RequiredArgsConstructor
public class CategoryService {

    private final CategoryRepository categoryRepository;
    private final AuditLogService auditLogService;
    // Package-private product-count lookup only, kept out of the public listing paths —
    // see CategoryDto.AdminResponse.
    private final com.alodra.repository.ProductRepository productRepository;

    private static final Pattern NON_ALNUM = Pattern.compile("[^a-z0-9]+");

    @Transactional(readOnly = true)
    public List<CategoryDto.Response> listActive() {
        return categoryRepository.findByActiveTrueOrderByDisplayOrderAsc().stream()
                .map(CategoryDto.Response::from).toList();
    }

    @Transactional(readOnly = true)
    public CategoryDto.Response getBySlug(String slug) {
        Category category = categoryRepository.findBySlugAndActiveTrue(slug)
                .orElseThrow(() -> new ResourceNotFoundException("Category not found: " + slug));
        return CategoryDto.Response.from(category);
    }

    /** Used by ProductService to resolve/validate a category by slug when creating/updating products. */
    @Transactional(readOnly = true)
    public Category getEntityBySlug(String slug) {
        return categoryRepository.findBySlug(slug)
                .orElseThrow(() -> new ResourceNotFoundException("Category not found: " + slug));
    }

    @Transactional(readOnly = true)
    public Page<CategoryDto.AdminResponse> adminList(Pageable pageable) {
        // One count query per category on this page (page size defaults to 50, admin-only,
        // low-cardinality table) — not worth a join for a value only the admin UI's
        // deactivation-confirmation warning needs.
        return categoryRepository.findAllByOrderByDisplayOrderAsc(pageable)
                .map(c -> CategoryDto.AdminResponse.from(c, productRepository.countByCategory_IdAndActiveTrue(c.getId())));
    }

    @Transactional
    public CategoryDto.Response create(CategoryDto.CreateRequest req) {
        return create(req, null);
    }

    @Transactional
    public CategoryDto.Response create(CategoryDto.CreateRequest req, UUID adminUserId) {
        Category category = new Category();
        category.setSlug(slugify(req.name()));
        category.setName(req.name());
        category.setDescription(req.description());
        category.setImageUrl(req.imageUrl());
        category.setDisplayOrder(req.displayOrder());
        category.setActive(true);
        CategoryDto.Response created = CategoryDto.Response.from(categoryRepository.save(category));
        if (adminUserId != null) {
            auditLogService.log(adminUserId, AuditAction.CATEGORY_CREATED, AuditTargetType.CATEGORY,
                    created.id().toString(), null, created);
        }
        return created;
    }

    @Transactional
    public CategoryDto.Response update(UUID id, CategoryDto.UpdateRequest req) {
        return update(id, req, null);
    }

    @Transactional
    public CategoryDto.Response update(UUID id, CategoryDto.UpdateRequest req, UUID adminUserId) {
        Category category = categoryRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Category not found: " + id));
        CategoryDto.Response before = CategoryDto.Response.from(category);
        category.setName(req.name());
        category.setDescription(req.description());
        category.setImageUrl(req.imageUrl());
        category.setDisplayOrder(req.displayOrder());
        category.setActive(req.active());
        CategoryDto.Response after = CategoryDto.Response.from(category);
        if (adminUserId != null) {
            auditLogService.log(adminUserId, AuditAction.CATEGORY_UPDATED, AuditTargetType.CATEGORY,
                    id.toString(), before, after);
        }
        return after;
    }

    @Transactional
    public CategoryDto.Response setImageUrl(UUID id, String imageUrl) {
        Category category = categoryRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Category not found: " + id));
        category.setImageUrl(imageUrl);
        return CategoryDto.Response.from(category);
    }

    private String slugify(String name) {
        String normalized = Normalizer.normalize(name, Normalizer.Form.NFD).toLowerCase();
        String slug = NON_ALNUM.matcher(normalized).replaceAll("-").replaceAll("(^-|-$)", "");
        if (categoryRepository.existsBySlug(slug)) {
            slug = slug + "-" + UUID.randomUUID().toString().substring(0, 6);
        }
        return slug;
    }
}

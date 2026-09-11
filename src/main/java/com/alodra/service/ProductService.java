package com.alodra.service;

import com.alodra.enums.AuditAction;
import com.alodra.service.AuditLogService;
import com.alodra.enums.AuditTargetType;
import com.alodra.entity.Category;
import com.alodra.service.CategoryService;
import com.alodra.exception.ResourceNotFoundException;
import com.alodra.dto.InventoryDto;
import com.alodra.service.InventoryService;
import com.alodra.repository.ReviewRepository;
import com.alodra.service.SettingsService;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import com.alodra.entity.InventoryMovement;
import com.alodra.entity.Product;
import com.alodra.controller.ProductController;
import com.alodra.dto.ProductDto;
import com.alodra.repository.ProductRepository;

@Service
@RequiredArgsConstructor
public class ProductService {

    /**
     * Phase 7 gap fix: reason recorded on the InventoryMovement created when a Product
     * Edit changes stockQuantity, so the movement history reads clearly even though the
     * general edit form has no dedicated "reason" field of its own (unlike the
     * Inventory page's stock-in/stock-out/adjust forms, which do).
     */
    static final String PRODUCT_EDIT_STOCK_REASON = "Product edit stock adjustment";

    /** How many products qualify for the "Bestseller" badge, globally, by real units sold. */
    private static final int BESTSELLER_BADGE_COUNT = 10;

    private final ProductRepository productRepository;
    private final CategoryService categoryService;
    private final AuditLogService auditLogService;
    // Reused, not reimplemented: routes any stockQuantity change made through the
    // general Product Edit form through the same InventoryService#adjust path the
    // Inventory page's "Adjust" action already uses — same row lock
    // (ProductRepository#findByIdForUpdate), same InventoryMovement write, same
    // INVENTORY_ADJUSTED audit convention. See update() below.
    private final InventoryService inventoryService;
    // Phase 12 — rating/badge data for storefront responses. See attachStorefrontData.
    private final ReviewRepository reviewRepository;
    private final SettingsService settingsService;

    // Paginated/filtered listing isn't cached — the parameter combinations (category x
    // query x price range x page) make the cache key space large relative to how often
    // any one combination is actually re-requested. getBySlug is the hot path (every
    // product page view) and has a trivial, high-hit-rate key, so that's what's cached
    // here. NOTE: because getBySlug is cached, the averageRating/reviewCount/badges it
    // returns can lag a fresh review or a bestseller-ranking shift by up to the cache's
    // TTL — the same staleness tradeoff every other cached field on this response
    // already accepts, not a new one introduced by this phase.
    @Transactional(readOnly = true)
    public Page<ProductDto.Response> list(String categorySlug, String query,
                                           BigDecimal minPrice, BigDecimal maxPrice, Pageable pageable) {
        // q, category, and price range are independent filters and, when several are
        // supplied together, must all apply (AND) — not one silently overriding
        // another. See ProductRepository#search.
        UUID categoryId = null;
        if (categorySlug != null && !categorySlug.isBlank()) {
            categoryId = categoryService.getEntityBySlug(categorySlug).getId();
        }
        String normalizedQuery = (query != null && !query.isBlank()) ? query.trim() : null;
        Page<Product> page = productRepository.search(categoryId, normalizedQuery, minPrice, maxPrice, pageable);
        return attachStorefrontData(page);
    }

    @Cacheable(value = "products", key = "#slug")
    @Transactional(readOnly = true)
    public ProductDto.Response getBySlug(String slug) {
        Product product = productRepository.findBySlugAndActiveTrue(slug)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + slug));
        return attachStorefrontData(List.of(product)).get(0);
    }

    /**
     * Attaches real rating/review-count/badge data to a page of products for a
     * storefront-facing response — exactly two extra queries total, however many
     * products are on the page (a batched rating summary, and the small fixed-size
     * bestseller-ID lookup), never one query per product.
     */
    private Page<ProductDto.Response> attachStorefrontData(Page<Product> page) {
        List<ProductDto.Response> responses = attachStorefrontData(page.getContent());
        return new org.springframework.data.domain.PageImpl<>(responses, page.getPageable(), page.getTotalElements());
    }

    private List<ProductDto.Response> attachStorefrontData(List<Product> products) {
        if (products.isEmpty()) {
            return List.of();
        }
        List<UUID> ids = products.stream().map(Product::getId).toList();

        Map<UUID, ReviewRepository.RatingSummary> ratingByProduct = new java.util.HashMap<>();
        for (ReviewRepository.RatingSummary summary : reviewRepository.ratingSummaryForProducts(ids)) {
            ratingByProduct.put(summary.getProductId(), summary);
        }

        Set<UUID> bestsellerIds = Set.copyOf(productRepository.findBestsellerProductIds(BESTSELLER_BADGE_COUNT));

        int newArrivalDays = parseNewArrivalDays(settingsService.getByKeys(Set.of("homepage.new_arrival_days"))
                .get("homepage.new_arrival_days"));
        Instant newArrivalCutoff = Instant.now().minus(newArrivalDays, ChronoUnit.DAYS);

        List<ProductDto.Response> result = new ArrayList<>(products.size());
        for (Product p : products) {
            ReviewRepository.RatingSummary summary = ratingByProduct.get(p.getId());
            Double avgRating = summary == null ? null : summary.getAvgRating();
            long reviewCount = summary == null ? 0L : summary.getReviewCount();

            List<String> badges = new ArrayList<>();
            if (p.getCreatedAt() != null && p.getCreatedAt().isAfter(newArrivalCutoff)) {
                badges.add("New");
            }
            if (bestsellerIds.contains(p.getId())) {
                badges.add("Bestseller");
            }

            result.add(ProductDto.Response.withStorefrontData(p, avgRating, reviewCount, List.copyOf(badges)));
        }
        return result;
    }

    private int parseNewArrivalDays(String raw) {
        try {
            return raw == null ? 30 : Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return 30; // same fail-safe stance as BrandSettingsService#parseAmount
        }
    }

    /** Package-private accessor used by CartService to validate stock without leaking the entity elsewhere. */
    public Product getEntityById(UUID id) {
        return productRepository.findById(id)
                .filter(Product::isActive)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + id));
    }

    @CacheEvict(value = "products", allEntries = true)
    @Transactional
    public ProductDto.Response create(ProductDto.CreateRequest req) {
        return create(req, null);
    }

    /**
     * Audited entry point, used by ProductController (which has the acting admin's id
     * from the request's JWT). The original create(req) above is kept, unaudited, for
     * existing callers (ProductServiceTest calls it directly) that don't have an admin
     * identity to pass — adding a required parameter to that signature would have broken
     * an existing, working test for no benefit, since the test isn't exercising the
     * audit path at all.
     */
    @CacheEvict(value = "products", allEntries = true)
    @Transactional
    public ProductDto.Response create(ProductDto.CreateRequest req, UUID adminUserId) {
        Category category = categoryService.getEntityBySlug(req.categorySlug());
        Product product = Product.builder()
                .slug(slugify(req.name()))
                .name(req.name())
                .category(category)
                .activeIngredient(req.activeIngredient())
                .activePercentage(req.activePercentage())
                .description(req.description())
                .price(req.price())
                .stockQuantity(req.stockQuantity())
                .imageUrl(req.imageUrl())
                .active(true)
                .build();
        ProductDto.Response created = ProductDto.Response.from(productRepository.save(product));
        if (adminUserId != null) {
            auditLogService.log(adminUserId, AuditAction.PRODUCT_CREATED, AuditTargetType.PRODUCT,
                    created.id().toString(), null, created);
        }
        return created;
    }

    @CacheEvict(value = "products", allEntries = true)
    @Transactional
    public ProductDto.Response update(UUID id, ProductDto.UpdateRequest req) {
        return update(id, req, null);
    }

    @CacheEvict(value = "products", allEntries = true)
    @Transactional
    public ProductDto.Response update(UUID id, ProductDto.UpdateRequest req, UUID adminUserId) {
        Product product = productRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + id));
        ProductDto.Response before = ProductDto.Response.from(product);

        // req.stockQuantity() is @NotNull @PositiveOrZero (ProductDto.UpdateRequest) —
        // Bean Validation already rejects a negative value before this method is ever
        // entered, so there is nothing further to validate here for that case.
        boolean stockChanged = !Objects.equals(product.getStockQuantity(), req.stockQuantity());

        Category category = categoryService.getEntityBySlug(req.categorySlug());
        product.setName(req.name());
        product.setCategory(category);
        product.setActiveIngredient(req.activeIngredient());
        product.setActivePercentage(req.activePercentage());
        product.setDescription(req.description());
        product.setPrice(req.price());
        // stockQuantity is intentionally NOT set directly here — see below.
        product.setImageUrl(req.imageUrl());
        product.setActive(req.active());

        if (stockChanged) {
            if (adminUserId != null) {
                // Same transaction (default REQUIRED propagation) as the rest of this
                // method: InventoryService#adjust takes the row lock
                // (ProductRepository#findByIdForUpdate), re-derives the delta against
                // the freshly-locked stock, writes the new stockQuantity onto this same
                // managed Product instance, and creates exactly one InventoryMovement +
                // one INVENTORY_ADJUSTED audit entry — the identical path the
                // Inventory page's "Adjust" action already uses. If anything below
                // this call fails, the whole transaction (including the movement) rolls
                // back together, so no partial update can occur.
                inventoryService.adjust(id,
                        new InventoryDto.AdjustmentRequest(req.stockQuantity(), PRODUCT_EDIT_STOCK_REASON),
                        adminUserId);
            } else {
                // No admin identity to attribute the movement to (InventoryMovement.
                // createdBy is NOT NULL) — falls back to the pre-fix direct write.
                // Unreachable from the real HTTP API: ProductController always resolves
                // a non-null admin id from the authenticated request before calling this
                // 3-arg overload; only a hypothetical caller using the unaudited 2-arg
                // update(id, req) overload would hit this branch.
                product.setStockQuantity(req.stockQuantity());
            }
        }

        ProductDto.Response after = ProductDto.Response.from(product);
        if (adminUserId != null) {
            auditLogService.log(adminUserId, AuditAction.PRODUCT_UPDATED, AuditTargetType.PRODUCT,
                    id.toString(), before, after);
        }
        return after;
    }

    @CacheEvict(value = "products", allEntries = true)
    @Transactional
    public ProductDto.Response setActive(UUID id, boolean active) {
        return setActive(id, active, null);
    }

    @CacheEvict(value = "products", allEntries = true)
    @Transactional
    public ProductDto.Response setActive(UUID id, boolean active, UUID adminUserId) {
        Product product = productRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + id));
        boolean wasActive = product.isActive();
        product.setActive(active);
        ProductDto.Response result = ProductDto.Response.from(product);
        if (adminUserId != null && wasActive != active) {
            AuditAction action = active ? AuditAction.PRODUCT_REACTIVATED : AuditAction.PRODUCT_DEACTIVATED;
            auditLogService.log(adminUserId, action, AuditTargetType.PRODUCT, id.toString(),
                    java.util.Map.of("active", wasActive), java.util.Map.of("active", active));
        }
        return result;
    }

    @CacheEvict(value = "products", allEntries = true)
    @Transactional
    public ProductDto.Response setImageUrl(UUID id, String imageUrl) {
        Product product = productRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + id));
        product.setImageUrl(imageUrl);
        return ProductDto.Response.from(product);
    }

    @Transactional(readOnly = true)
    public Page<ProductDto.Response> adminList(Pageable pageable) {
        return productRepository.findAll(pageable).map(ProductDto.Response::from);
    }

    private static final Pattern NON_ALNUM = Pattern.compile("[^a-z0-9]+");

    private String slugify(String name) {
        String normalized = Normalizer.normalize(name, Normalizer.Form.NFD).toLowerCase();
        String slug = NON_ALNUM.matcher(normalized).replaceAll("-").replaceAll("(^-|-$)", "");
        // append a short suffix to avoid collisions instead of failing the request
        return slug + "-" + UUID.randomUUID().toString().substring(0, 6);
    }
}

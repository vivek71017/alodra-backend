package com.alodra.product;

import com.alodra.entity.Category;
import com.alodra.service.CategoryService;
import com.alodra.dto.InventoryDto;
import com.alodra.service.InventoryService;
import com.alodra.repository.ReviewRepository;
import com.alodra.service.SettingsService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.alodra.entity.InventoryMovement;
import com.alodra.entity.Product;
import com.alodra.dto.ProductDto;
import com.alodra.repository.ProductRepository;
import com.alodra.service.ProductService;

@ExtendWith(MockitoExtension.class)
class ProductServiceTest {

    @Mock
    private ProductRepository productRepository;

    @Mock
    private CategoryService categoryService;

    @Mock
    private InventoryService inventoryService;

    @Mock
    private ReviewRepository reviewRepository;

    @Mock
    private SettingsService settingsService;

    @InjectMocks
    private ProductService productService;

    private Category lotionCategory() {
        Category category = new Category();
        category.setId(UUID.randomUUID());
        category.setSlug("lotion");
        category.setName("Lotion");
        return category;
    }

    /**
     * list()/getBySlug() now always call reviewRepository/settingsService via
     * attachStorefrontData — stubbed with lenient() so tests that don't specifically
     * assert on rating/badge behavior aren't forced to restub these on every call;
     * Mockito's strict-stubbing mode would otherwise fail those tests over an
     * unrelated unused stub.
     */
    private void stubEmptyStorefrontData() {
        lenient().when(reviewRepository.ratingSummaryForProducts(org.mockito.ArgumentMatchers.anyList()))
                .thenReturn(List.of());
        lenient().when(productRepository.findBestsellerProductIds(org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(List.of());
        lenient().when(settingsService.getByKeys(org.mockito.ArgumentMatchers.anySet()))
                .thenReturn(Map.of("homepage.new_arrival_days", "30"));
    }

    private ProductDto.UpdateRequest updateRequestWithStock(int stockQuantity) {
        return new ProductDto.UpdateRequest(
                "Test", "lotion", "Niacinamide", "10%", "desc",
                new BigDecimal("100"), stockQuantity, null, true
        );
    }

    @Test
    void createGeneratesUrlSafeUniqueSlug() {
        when(categoryService.getEntityBySlug("lotion")).thenReturn(lotionCategory());
        when(productRepository.save(any(Product.class))).thenAnswer(invocation -> invocation.getArgument(0));

        var request = new ProductDto.CreateRequest(
                "Niacinamide 10% Lotion", "lotion", "Niacinamide", "10%",
                "Evens tone and refines texture.", new BigDecimal("549.00"), 120, null
        );

        ProductDto.Response result = productService.create(request);

        assertThat(result.slug()).matches("niacinamide-10-lotion-[a-f0-9]{6}");
        assertThat(result.price()).isEqualByComparingTo("549.00");
        assertThat(result.category().slug()).isEqualTo("lotion");
    }

    @Test
    void setActiveTogglesTheProductsVisibility() {
        UUID id = UUID.randomUUID();
        Product product = Product.builder().id(id).slug("test").name("Test")
                .category(lotionCategory()).price(new BigDecimal("100")).active(true).stockQuantity(5).build();
        when(productRepository.findById(id)).thenReturn(Optional.of(product));

        ProductDto.Response result = productService.setActive(id, false);

        assertThat(result).isNotNull();
        assertThat(product.isActive()).isFalse();
    }

    // --- Phase 7 gap-fix: Product Edit stock-change routing to InventoryService ---

    @Test
    void updateWithUnchangedStockNeverTouchesInventoryService() {
        UUID id = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();
        Product product = Product.builder().id(id).slug("test").name("Old Name")
                .category(lotionCategory()).price(new BigDecimal("50")).active(true).stockQuantity(20).build();
        when(productRepository.findById(id)).thenReturn(Optional.of(product));
        when(categoryService.getEntityBySlug("lotion")).thenReturn(lotionCategory());

        ProductDto.Response result = productService.update(id, updateRequestWithStock(20), adminId);

        verifyNoInteractions(inventoryService);
        assertThat(result.name()).isEqualTo("Test");
        assertThat(result.stockQuantity()).isEqualTo(20);
        assertThat(product.getStockQuantity()).isEqualTo(20);
    }

    @Test
    void updateWithIncreasedStockDelegatesToInventoryServiceAsOneAdjustment() {
        UUID id = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();
        Product product = Product.builder().id(id).slug("test").name("Old Name")
                .category(lotionCategory()).price(new BigDecimal("50")).active(true).stockQuantity(20).build();
        when(productRepository.findById(id)).thenReturn(Optional.of(product));
        when(categoryService.getEntityBySlug("lotion")).thenReturn(lotionCategory());

        productService.update(id, updateRequestWithStock(30), adminId);

        ArgumentCaptor<InventoryDto.AdjustmentRequest> captor =
                ArgumentCaptor.forClass(InventoryDto.AdjustmentRequest.class);
        verify(inventoryService).adjust(eq(id), captor.capture(), eq(adminId));
        assertThat(captor.getValue().targetStock()).isEqualTo(30);
        assertThat(captor.getValue().reason()).isEqualTo(ProductService.PRODUCT_EDIT_STOCK_REASON);
        // ProductService itself never calls setStockQuantity when delegating — the mock
        // InventoryService performs no side effect, so the field staying at its
        // pre-call value (20) here is evidence the direct-write path was NOT taken.
        assertThat(product.getStockQuantity()).isEqualTo(20);
    }

    @Test
    void updateWithDecreasedStockDelegatesToInventoryServiceAsOneAdjustment() {
        UUID id = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();
        Product product = Product.builder().id(id).slug("test").name("Old Name")
                .category(lotionCategory()).price(new BigDecimal("50")).active(true).stockQuantity(20).build();
        when(productRepository.findById(id)).thenReturn(Optional.of(product));
        when(categoryService.getEntityBySlug("lotion")).thenReturn(lotionCategory());

        productService.update(id, updateRequestWithStock(12), adminId);

        ArgumentCaptor<InventoryDto.AdjustmentRequest> captor =
                ArgumentCaptor.forClass(InventoryDto.AdjustmentRequest.class);
        verify(inventoryService).adjust(eq(id), captor.capture(), eq(adminId));
        assertThat(captor.getValue().targetStock()).isEqualTo(12);
        assertThat(captor.getValue().reason()).isEqualTo(ProductService.PRODUCT_EDIT_STOCK_REASON);
    }

    @Test
    void updateWithoutAdminIdFallsBackToDirectWriteAndSkipsInventoryService() {
        // Only reachable via the unaudited 2-arg update(id, req) overload — no real HTTP
        // path exercises this, but it must not crash (InventoryMovement.createdBy is
        // NOT NULL, so routing a null admin id into InventoryService would fail).
        UUID id = UUID.randomUUID();
        Product product = Product.builder().id(id).slug("test").name("Old Name")
                .category(lotionCategory()).price(new BigDecimal("50")).active(true).stockQuantity(20).build();
        when(productRepository.findById(id)).thenReturn(Optional.of(product));
        when(categoryService.getEntityBySlug("lotion")).thenReturn(lotionCategory());

        ProductDto.Response result = productService.update(id, updateRequestWithStock(30));

        verifyNoInteractions(inventoryService);
        assertThat(result.stockQuantity()).isEqualTo(30);
        assertThat(product.getStockQuantity()).isEqualTo(30);
    }

    // --- list(): category + search filter combination (regression coverage for the bug
    // where supplying both q and category used to silently apply only one of them) ---

    private Product productNamed(String name) {
        return Product.builder().id(UUID.randomUUID()).slug(slugify(name)).name(name)
                .category(lotionCategory()).price(new BigDecimal("50")).active(true).stockQuantity(20).build();
    }

    private String slugify(String name) {
        return name.toLowerCase().replace(" ", "-");
    }

    @Test
    void listWithOnlyCategoryPassesNullQueryAndTheResolvedCategoryId() {
        stubEmptyStorefrontData();
        Category category = lotionCategory();
        when(categoryService.getEntityBySlug("lotion")).thenReturn(category);
        Pageable pageable = PageRequest.of(0, 20);
        Page<Product> page = new PageImpl<>(List.of(productNamed("Niacinamide Lotion")));
        when(productRepository.search(eq(category.getId()), isNull(), isNull(), isNull(), eq(pageable))).thenReturn(page);

        Page<ProductDto.Response> result = productService.list("lotion", null, null, null, pageable);

        assertThat(result.getContent()).hasSize(1);
        verify(productRepository).search(eq(category.getId()), isNull(), isNull(), isNull(), eq(pageable));
    }

    @Test
    void listWithOnlySearchPassesNullCategoryAndNeverResolvesACategory() {
        stubEmptyStorefrontData();
        Pageable pageable = PageRequest.of(0, 20);
        Page<Product> page = new PageImpl<>(List.of(productNamed("Ceramide Moisturizer")));
        when(productRepository.search(isNull(), eq("ceramide"), isNull(), isNull(), eq(pageable))).thenReturn(page);

        Page<ProductDto.Response> result = productService.list(null, "ceramide", null, null, pageable);

        assertThat(result.getContent()).hasSize(1);
        verifyNoInteractions(categoryService);
    }

    @Test
    void listWithBothCategoryAndSearchAppliesBothFiltersTogether() {
        // Regression test: previously, supplying both q and category silently ignored
        // category and searched across the whole catalog instead of within it.
        stubEmptyStorefrontData();
        Category category = lotionCategory();
        when(categoryService.getEntityBySlug("lotion")).thenReturn(category);
        Pageable pageable = PageRequest.of(0, 20);
        Page<Product> page = new PageImpl<>(List.of(productNamed("Niacinamide Lotion")));
        when(productRepository.search(eq(category.getId()), eq("niacinamide"), isNull(), isNull(), eq(pageable))).thenReturn(page);

        Page<ProductDto.Response> result = productService.list("lotion", "niacinamide", null, null, pageable);

        assertThat(result.getContent()).hasSize(1);
        verify(productRepository).search(eq(category.getId()), eq("niacinamide"), isNull(), isNull(), eq(pageable));
    }

    @Test
    void listWithNeitherFilterPassesAllParamsAsNull() {
        stubEmptyStorefrontData();
        Pageable pageable = PageRequest.of(0, 20);
        Page<Product> page = new PageImpl<>(List.of(productNamed("Zinc Matte Sunscreen")));
        when(productRepository.search(isNull(), isNull(), isNull(), isNull(), eq(pageable))).thenReturn(page);

        productService.list(null, null, null, null, pageable);

        verify(productRepository).search(isNull(), isNull(), isNull(), isNull(), eq(pageable));
        verifyNoInteractions(categoryService);
    }

    @Test
    void listPassesMinAndMaxPriceThroughToTheRepository() {
        stubEmptyStorefrontData();
        Pageable pageable = PageRequest.of(0, 20);
        Page<Product> page = new PageImpl<>(List.of(productNamed("Niacinamide Lotion")));
        BigDecimal min = new BigDecimal("200");
        BigDecimal max = new BigDecimal("800");
        when(productRepository.search(isNull(), isNull(), eq(min), eq(max), eq(pageable))).thenReturn(page);

        productService.list(null, null, min, max, pageable);

        verify(productRepository).search(isNull(), isNull(), eq(min), eq(max), eq(pageable));
    }

    // --- Phase 12: storefront rating/badge attachment ---

    @Test
    void listAttachesRealAverageRatingAndReviewCountFromTheBatchedQuery() {
        Pageable pageable = PageRequest.of(0, 20);
        Product product = productNamed("Niacinamide Lotion");
        Page<Product> page = new PageImpl<>(List.of(product));
        when(productRepository.search(isNull(), isNull(), isNull(), isNull(), eq(pageable))).thenReturn(page);
        when(reviewRepository.ratingSummaryForProducts(List.of(product.getId())))
                .thenReturn(List.of(ratingSummary(product.getId(), 4.5, 12)));
        when(productRepository.findBestsellerProductIds(10)).thenReturn(List.of());
        when(settingsService.getByKeys(org.mockito.ArgumentMatchers.anySet()))
                .thenReturn(Map.of("homepage.new_arrival_days", "30"));

        Page<ProductDto.Response> result = productService.list(null, null, null, null, pageable);

        assertThat(result.getContent().get(0).averageRating()).isEqualTo(4.5);
        assertThat(result.getContent().get(0).reviewCount()).isEqualTo(12);
    }

    @Test
    void listMarksAProductBestsellerOnlyWhenItsIdIsInTheRealSalesBasedSet() {
        // Regression test for "do not claim Bestseller without a reliable basis" —
        // the badge must come from ProductRepository#findBestsellerProductIds (real
        // units sold), never a hardcoded/inferred flag.
        Pageable pageable = PageRequest.of(0, 20);
        Product bestseller = productNamed("Zinc Matte Sunscreen");
        Product ordinary = productNamed("Ceramide Moisturizer");
        Page<Product> page = new PageImpl<>(List.of(bestseller, ordinary));
        when(productRepository.search(isNull(), isNull(), isNull(), isNull(), eq(pageable))).thenReturn(page);
        when(reviewRepository.ratingSummaryForProducts(List.of(bestseller.getId(), ordinary.getId())))
                .thenReturn(List.of());
        when(productRepository.findBestsellerProductIds(10)).thenReturn(List.of(bestseller.getId()));
        when(settingsService.getByKeys(org.mockito.ArgumentMatchers.anySet()))
                .thenReturn(Map.of("homepage.new_arrival_days", "30"));

        Page<ProductDto.Response> result = productService.list(null, null, null, null, pageable);

        Map<UUID, ProductDto.Response> byId = new java.util.HashMap<>();
        result.getContent().forEach(r -> byId.put(r.id(), r));
        assertThat(byId.get(bestseller.getId()).badges()).contains("Bestseller");
        assertThat(byId.get(ordinary.getId()).badges()).doesNotContain("Bestseller");
    }

    @Test
    void listMarksARecentlyCreatedProductNewUsingTheConfiguredThreshold() {
        Pageable pageable = PageRequest.of(0, 20);
        Product product = productNamed("Brand New Serum"); // createdAt = now, via @PrePersist-equivalent builder default
        Page<Product> page = new PageImpl<>(List.of(product));
        when(productRepository.search(isNull(), isNull(), isNull(), isNull(), eq(pageable))).thenReturn(page);
        when(reviewRepository.ratingSummaryForProducts(List.of(product.getId()))).thenReturn(List.of());
        when(productRepository.findBestsellerProductIds(10)).thenReturn(List.of());
        when(settingsService.getByKeys(org.mockito.ArgumentMatchers.anySet()))
                .thenReturn(Map.of("homepage.new_arrival_days", "30"));
        product.onCreate(); // sets createdAt = now via the entity's own lifecycle hook

        Page<ProductDto.Response> result = productService.list(null, null, null, null, pageable);

        assertThat(result.getContent().get(0).badges()).contains("New");
    }

    private ReviewRepository.RatingSummary ratingSummary(UUID productId, double avg, long count) {
        return new ReviewRepository.RatingSummary() {
            @Override
            public UUID getProductId() { return productId; }
            @Override
            public Double getAvgRating() { return avg; }
            @Override
            public Long getReviewCount() { return count; }
        };
    }
}

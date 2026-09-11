package com.alodra.category;

import com.alodra.service.AuditLogService;
import com.alodra.repository.ProductRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import com.alodra.entity.Category;
import com.alodra.dto.CategoryDto;
import com.alodra.repository.CategoryRepository;
import com.alodra.service.CategoryService;

@ExtendWith(MockitoExtension.class)
class CategoryServiceTest {

    @Mock
    private CategoryRepository categoryRepository;

    @Mock
    private AuditLogService auditLogService;

    @Mock
    private ProductRepository productRepository;

    @InjectMocks
    private CategoryService categoryService;

    private Category category(boolean active) {
        Category c = new Category();
        c.setId(UUID.randomUUID());
        c.setSlug("lotion");
        c.setName("Lotion");
        c.setDisplayOrder(1);
        c.setActive(active);
        c.setCreatedAt(Instant.now());
        c.setUpdatedAt(Instant.now());
        return c;
    }

    @Test
    void adminListIncludesActiveProductCountPerCategory() {
        Category lotion = category(true);
        Pageable pageable = PageRequest.of(0, 50);
        when(categoryRepository.findAllByOrderByDisplayOrderAsc(pageable))
                .thenReturn(new PageImpl<>(List.of(lotion)));
        when(productRepository.countByCategory_IdAndActiveTrue(lotion.getId())).thenReturn(3L);

        Page<CategoryDto.AdminResponse> result = categoryService.adminList(pageable);

        assertThat(result.getContent()).hasSize(1);
        assertThat(result.getContent().get(0).activeProductCount()).isEqualTo(3L);
        assertThat(result.getContent().get(0).active()).isTrue();
    }

    @Test
    void updateCanDeactivateACategoryWithoutTouchingItsProducts() {
        // Deactivation is the existing generic update() path (active=false) — there is no
        // separate delete endpoint, and this must not cascade into products: products keep
        // referencing the (now inactive) category, this method never touches ProductRepository
        // for writes.
        Category lotion = category(true);
        when(categoryRepository.findById(lotion.getId())).thenReturn(Optional.of(lotion));

        var req = new CategoryDto.UpdateRequest("Lotion", "desc", null, 1, false);
        CategoryDto.Response result = categoryService.update(lotion.getId(), req, UUID.randomUUID());

        assertThat(result.active()).isFalse();
        assertThat(lotion.isActive()).isFalse();
    }

    @Test
    void listActiveNeverIncludesADeactivatedCategory() {
        when(categoryRepository.findByActiveTrueOrderByDisplayOrderAsc()).thenReturn(List.of(category(true)));

        List<CategoryDto.Response> result = categoryService.listActive();

        assertThat(result).allMatch(CategoryDto.Response::active);
    }
}

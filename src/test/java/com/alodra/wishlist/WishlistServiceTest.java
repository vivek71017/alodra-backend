package com.alodra.wishlist;

import com.alodra.entity.Category;
import com.alodra.entity.Product;
import com.alodra.repository.ProductRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.alodra.dto.WishlistDto;
import com.alodra.entity.WishlistItem;
import com.alodra.repository.WishlistRepository;
import com.alodra.service.WishlistService;

@ExtendWith(MockitoExtension.class)
class WishlistServiceTest {

    @Mock private WishlistRepository wishlistRepository;
    @Mock private ProductRepository productRepository;

    @InjectMocks
    private WishlistService wishlistService;

    private final UUID userId = UUID.randomUUID();
    private final UUID productId = UUID.randomUUID();

    private Category lotionCategory() {
        Category category = new Category();
        category.setId(UUID.randomUUID());
        category.setSlug("lotion");
        category.setName("Lotion");
        return category;
    }

    @Test
    void addingTheSameProductTwiceIsIdempotent() {
        when(wishlistRepository.existsByUserIdAndProductId(userId, productId)).thenReturn(true);

        wishlistService.add(userId, productId);

        verify(wishlistRepository, never()).save(any());
    }

    @Test
    void addingANewProductSavesIt() {
        Product product = Product.builder()
                .id(productId).slug("test").name("Test").category(lotionCategory())
                .price(new BigDecimal("100")).active(true).stockQuantity(5).build();

        when(wishlistRepository.existsByUserIdAndProductId(userId, productId)).thenReturn(false);
        when(productRepository.findById(productId)).thenReturn(Optional.of(product));

        wishlistService.add(userId, productId);

        verify(wishlistRepository).save(any(WishlistItem.class));
    }

    @Test
    void listResolvesStoredIdsIntoFullProductResponses() {
        Product product = Product.builder()
                .id(productId).slug("niacinamide-lotion").name("Niacinamide Lotion")
                .category(lotionCategory()).price(new BigDecimal("549")).active(true).stockQuantity(10).build();

        when(wishlistRepository.findByUserId(userId)).thenReturn(List.of(new WishlistItem(userId, productId)));
        when(productRepository.findById(productId)).thenReturn(Optional.of(product));

        WishlistDto.Response result = wishlistService.list(userId);

        assertThat(result.products()).hasSize(1);
        assertThat(result.products().get(0).name()).isEqualTo("Niacinamide Lotion");
    }
}

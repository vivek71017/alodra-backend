package com.alodra.banner;

import com.alodra.service.AuditLogService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.alodra.entity.Banner;
import com.alodra.dto.BannerDto;
import com.alodra.repository.BannerRepository;
import com.alodra.service.BannerService;

@ExtendWith(MockitoExtension.class)
class BannerServiceTest {

    @Mock
    private BannerRepository bannerRepository;

    @Mock
    private AuditLogService auditLogService;

    @InjectMocks
    private BannerService bannerService;

    @Test
    void setImageUrlUpdatesTheBannerAfterCreation() {
        // Mirrors the two-step admin flow: create the banner (imageUrl may be null,
        // V23__banner_image_nullable.sql), then upload its image against the known id.
        Banner banner = new Banner();
        banner.setId(UUID.randomUUID());
        banner.setTitle("Summer Sale");
        when(bannerRepository.findById(banner.getId())).thenReturn(Optional.of(banner));

        BannerDto.Response result = bannerService.setImageUrl(banner.getId(), "https://bucket.s3/banners/x.png");

        assertThat(result.imageUrl()).isEqualTo("https://bucket.s3/banners/x.png");
        assertThat(banner.getImageUrl()).isEqualTo("https://bucket.s3/banners/x.png");
    }

    @Test
    void listActiveDelegatesToTheImageNotNullFilteredQuery() {
        // The repository method itself (findByActiveTrueAndImageUrlIsNotNullOrderByDisplayOrderAsc)
        // is what actually excludes imageless banners — this test just pins that
        // BannerService calls that method and not the old imageUrl-agnostic one.
        Banner withImage = new Banner();
        withImage.setId(UUID.randomUUID());
        withImage.setImageUrl("https://bucket.s3/banners/a.png");
        when(bannerRepository.findByActiveTrueAndImageUrlIsNotNullOrderByDisplayOrderAsc())
                .thenReturn(List.of(withImage));

        List<BannerDto.Response> result = bannerService.listActive();

        assertThat(result).hasSize(1);
        assertThat(result.get(0).imageUrl()).isNotNull();
    }

    @Test
    void createWithoutAnImageUrlSucceeds() {
        when(bannerRepository.save(org.mockito.ArgumentMatchers.any(Banner.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        var req = new BannerDto.Request("New Arrivals", "Shop now", null, "/shop", 1, false);
        BannerDto.Response result = bannerService.create(req);

        assertThat(result.imageUrl()).isNull();
        assertThat(result.active()).isFalse();
    }
}

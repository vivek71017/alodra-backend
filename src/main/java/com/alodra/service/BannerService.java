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

import java.util.List;
import java.util.UUID;

import com.alodra.entity.Banner;
import com.alodra.dto.BannerDto;
import com.alodra.repository.BannerRepository;

@Service
@RequiredArgsConstructor
public class BannerService {

    private final BannerRepository bannerRepository;
    private final AuditLogService auditLogService;

    @Transactional(readOnly = true)
    public List<BannerDto.Response> listActive() {
        return bannerRepository.findByActiveTrueAndImageUrlIsNotNullOrderByDisplayOrderAsc().stream()
                .map(BannerDto.Response::from).toList();
    }

    @Transactional(readOnly = true)
    public Page<BannerDto.Response> adminList(Pageable pageable) {
        return bannerRepository.findAllByOrderByDisplayOrderAsc(pageable).map(BannerDto.Response::from);
    }

    @Transactional
    public BannerDto.Response create(BannerDto.Request req) {
        return create(req, null);
    }

    @Transactional
    public BannerDto.Response create(BannerDto.Request req, UUID adminUserId) {
        Banner banner = new Banner();
        applyFields(banner, req);
        BannerDto.Response created = BannerDto.Response.from(bannerRepository.save(banner));
        if (adminUserId != null) {
            auditLogService.log(adminUserId, AuditAction.BANNER_CREATED, AuditTargetType.BANNER,
                    created.id().toString(), null, created);
        }
        return created;
    }

    @Transactional
    public BannerDto.Response update(UUID id, BannerDto.Request req) {
        return update(id, req, null);
    }

    @Transactional
    public BannerDto.Response update(UUID id, BannerDto.Request req, UUID adminUserId) {
        Banner banner = bannerRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Banner not found: " + id));
        BannerDto.Response before = BannerDto.Response.from(banner);
        applyFields(banner, req);
        BannerDto.Response after = BannerDto.Response.from(banner);
        if (adminUserId != null) {
            auditLogService.log(adminUserId, AuditAction.BANNER_UPDATED, AuditTargetType.BANNER,
                    id.toString(), before, after);
        }
        return after;
    }

    @Transactional
    public void delete(UUID id) {
        delete(id, null);
    }

    @Transactional
    public void delete(UUID id, UUID adminUserId) {
        Banner banner = bannerRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Banner not found: " + id));
        BannerDto.Response before = BannerDto.Response.from(banner);
        bannerRepository.deleteById(id);
        if (adminUserId != null) {
            auditLogService.log(adminUserId, AuditAction.BANNER_DELETED, AuditTargetType.BANNER,
                    id.toString(), before, null);
        }
    }

    @Transactional
    public BannerDto.Response setImageUrl(UUID id, String imageUrl) {
        Banner banner = bannerRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Banner not found: " + id));
        banner.setImageUrl(imageUrl);
        return BannerDto.Response.from(banner);
    }

    private void applyFields(Banner banner, BannerDto.Request req) {
        banner.setTitle(req.title());
        banner.setSubtitle(req.subtitle());
        banner.setImageUrl(req.imageUrl());
        banner.setLinkUrl(req.linkUrl());
        banner.setDisplayOrder(req.displayOrder());
        banner.setActive(req.active());
    }
}

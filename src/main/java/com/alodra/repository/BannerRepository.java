package com.alodra.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

import com.alodra.entity.Banner;

public interface BannerRepository extends JpaRepository<Banner, UUID> {
    // imageUrl is not null too (not just active) since V23 made it nullable at the
    // column level — a banner created but not yet given an image should never reach the
    // public homepage as a broken/empty slot, even if an admin marks it active early.
    List<Banner> findByActiveTrueAndImageUrlIsNotNullOrderByDisplayOrderAsc();
    Page<Banner> findAllByOrderByDisplayOrderAsc(Pageable pageable);
}

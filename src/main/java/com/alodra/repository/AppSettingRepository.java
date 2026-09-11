package com.alodra.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

import com.alodra.entity.AppSetting;

public interface AppSettingRepository extends JpaRepository<AppSetting, String> {
    List<AppSetting> findByCategory(String category);
}

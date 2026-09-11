package com.alodra.enums;

import com.alodra.service.DashboardService;
import com.alodra.service.InventoryService;
import com.alodra.service.SettingsService;

/**
 * The 3-way status shown per product on the admin Inventory page (distinct from Phase
 * 6's dashboard low-stock panel, which is a single combined "at or below threshold"
 * watchlist — see DashboardService#buildLowStock). Here a product is classified into
 * EXACTLY one of these three states for the "Status" column/filter, matching the admin
 * UI spec's single-label-per-row table (In Stock / Low / Out).
 */
public enum InventoryStatus {
    IN_STOCK,
    LOW_STOCK,
    OUT_OF_STOCK;

    /**
     * threshold >= 0 is guaranteed by SettingsService.DEFAULTS / InventoryService's
     * defensive parse fallback — never negative. Zero stock is always OUT_OF_STOCK,
     * never LOW_STOCK, even if threshold is 0 — this mirrors the admin UI's example
     * table, where "Out" and "Low" are presented as visibly different states.
     */
    public static InventoryStatus classify(int stockQuantity, int threshold) {
        if (stockQuantity == 0) return OUT_OF_STOCK;
        if (stockQuantity <= threshold) return LOW_STOCK;
        return IN_STOCK;
    }
}

package com.alodra.enums;

import com.alodra.entity.Refund;
import com.alodra.service.RefundService;

/**
 * What kind of thing an audit entry is about. Only the target types this phase actually
 * audits are listed — new ones get added in the phases that implement the underlying
 * feature, not speculatively ahead of time. (Refund actions target ORDER, not a
 * separate REFUND type — see RefundService — since every refund audit entry is really
 * "this order's refund state changed".)
 */
public enum AuditTargetType {
    CUSTOMER,
    ORDER,
    PRODUCT,
    COUPON,
    BANNER,
    CATEGORY,
    SETTINGS,
    INVENTORY_ITEM,
    // Phase 13: the target of an ADMIN_LOGIN_SUCCEEDED entry is the admin account
    // itself, logging in — not any of the resource types above.
    ADMIN_ACCOUNT
}

package com.alodra.enums;

import com.alodra.service.AuthService;
import com.alodra.service.CouponService;
import com.alodra.entity.InventoryMovement;
import com.alodra.service.ProductService;
import com.alodra.config.RateLimitFilter;

/**
 * Fixed, compile-time-safe set of audit action labels. Deliberately only includes
 * actions actually wired into a real code path as of the phase that added them —
 * REFUND_SUCCEEDED, INVENTORY_ADJUSTED, and similar events from the master spec's full
 * list get added in the phase that implements the underlying feature, not
 * speculatively ahead of time. Never constructed from client input — every call site
 * in this codebase passes a literal enum constant, so there's no path for a caller to
 * invent an arbitrary action string.
 *
 * Note on naming vs. actual behavior: PRODUCT_DEACTIVATED / PRODUCT_REACTIVATED are used
 * instead of the master spec's example "PRODUCT_DELETED" — this codebase's product
 * "delete" endpoint (DELETE /api/v1/products/{id}) is a soft deactivate
 * (ProductService#setActive(id, false)), not a real delete. Naming the audit action after
 * what the code actually does, rather than the spec's example name for a feature that
 * doesn't exist, avoids a misleading audit trail. Same reasoning applies to categories
 * having no delete endpoint at all — there is no CATEGORY_DELETED because there is
 * nothing in the codebase that could produce one. Likewise there is no COUPON_UPDATED —
 * CouponService only ever supported create and activate/deactivate, never an edit of an
 * existing coupon's terms — confirmed absent during the Phase 1 completion check.
 */
public enum AuditAction {
    CUSTOMER_ENABLED,
    CUSTOMER_DISABLED,
    CUSTOMER_FORCE_LOGOUT,
    CUSTOMER_PASSWORD_RESET_TRIGGERED,

    ORDER_STATUS_CHANGED,
    REFUND_REQUESTED,
    REFUND_SUCCEEDED,
    REFUND_FAILED,

    PRODUCT_CREATED,
    PRODUCT_UPDATED,
    PRODUCT_DEACTIVATED,
    PRODUCT_REACTIVATED,

    COUPON_CREATED,
    COUPON_ENABLED,
    COUPON_DISABLED,

    BANNER_CREATED,
    BANNER_UPDATED,
    BANNER_DELETED,

    CATEGORY_CREATED,
    CATEGORY_UPDATED,

    SETTINGS_CHANGED,

    // Phase 7 — manual admin stock changes only (see InventoryMovement's javadoc for
    // why order-driven stock changes from checkout/restock are NOT logged here).
    INVENTORY_STOCK_IN,
    INVENTORY_STOCK_OUT,
    INVENTORY_ADJUSTED,

    // Phase 13 — an ADMIN-role account successfully authenticating (any method: email
    // password, Google, or in principle phone-OTP, though that flow only ever creates
    // CUSTOMER accounts today). Deliberately does NOT have a *_FAILED counterpart here:
    // failed login attempts are already covered by RateLimitFilter's per-IP auth
    // limiter and AuthService's per-account lockout, and logging every failed attempt
    // with enough detail to be useful (which email was tried) would cut against this
    // codebase's existing no-enumeration design in AuthService — see this phase's audit
    // report for the reasoning and the recommended production-grade alternative (a
    // dedicated security-events sink, not this admin-mutation audit trail).
    ADMIN_LOGIN_SUCCEEDED
}

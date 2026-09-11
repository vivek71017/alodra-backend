-- Phase 7: admin-initiated inventory movement history (STOCK_IN / STOCK_OUT /
-- ADJUSTMENT). This does NOT change how products.stock_quantity itself is read or
-- written by checkout/restock (OrderService#checkout, #restock, #cancelAbandonedOrders,
-- #markRefunded) — that lifecycle already correctly decrements/restores stock with
-- row-level locking (findByIdForUpdate) and is left untouched. This table is purely the
-- new admin-facing audit trail for MANUAL stock changes an admin makes outside the
-- order lifecycle — append-only, same pattern as audit_logs (V18): no update/delete
-- path exists anywhere in the application for this table.
--
-- No new "current stock" column is introduced anywhere — products.stock_quantity
-- (added in V1) remains the single source of truth for a product's current stock.
-- This table only records the history of manual changes to it.

create table inventory_movements (
    id uuid primary key,
    product_id uuid not null references products(id),
    movement_type varchar(16) not null,
    quantity_change integer not null,
    stock_before integer not null check (stock_before >= 0),
    stock_after integer not null check (stock_after >= 0),
    reason varchar(500),
    -- No FK to users(id) — same reasoning as audit_logs.admin_user_id (V18): this
    -- history must outlive the admin account that created it.
    created_by uuid not null,
    created_at timestamptz not null
);

-- The only query shape the movement-history endpoint issues: all movements for one
-- product, newest first.
create index idx_inventory_movements_product on inventory_movements (product_id, created_at desc);

-- No new table/column for the low-stock threshold setting: it's stored as an ordinary
-- row in the existing generic app_settings table (V12), under a new "inventory"
-- category, exactly like the existing tax/shipping/payment settings — see
-- SettingsService.DEFAULTS. Nothing to migrate for that; the row is created lazily the
-- first time an admin changes it away from its compiled-in default, same as every
-- other setting.

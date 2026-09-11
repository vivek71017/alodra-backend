-- Phase 6: admin dashboard/analytics. Indexes only — no table or column changes.
--
-- Every one of these backs a real query shape the dashboard actually issues (date-range
-- filtering and time-bucketed aggregation on orders/users, top-product aggregation via
-- order_items, and refund analytics by status/date) — see DashboardService and the new
-- repository queries in OrderRepository/UserRepository/RefundRepository. None are
-- speculative.

-- Every dashboard query filters orders by created_at (date range) and the revenue/
-- orders-over-time series buckets by it — idx_orders_status already exists (V4) for
-- status filtering, but there was no index at all on created_at until now, so every
-- range query would have been a sequential scan.
create index idx_orders_created_at on orders (created_at);

-- New-customers-over-time and the "new customers in range" overview metric both filter
-- users by created_at (scoped to role = 'CUSTOMER' at query time).
create index idx_users_created_at on users (created_at);

-- Top-products/top-categories aggregation groups order_items by product_id (and joins
-- to products for the category rollup) — order_items previously had only
-- idx_order_items_order (on order_id, from V4), nothing on product_id.
create index idx_order_items_product on order_items (product_id);

-- Refund analytics (count/amount by status, refund rate) filters and groups by status.
create index idx_refunds_status on refunds (status);

-- Refund analytics also filters by date range (refund.createdAt), independently of the
-- order_id lookup idx_refunds_order (V19) already covers.
create index idx_refunds_created_at on refunds (created_at);

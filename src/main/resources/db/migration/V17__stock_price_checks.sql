-- Defense-in-depth: these were previously enforced only by Bean Validation at
-- the application layer (audit Medium-1). Adding them at the DB level too so
-- a future direct write, migration bug, or validation-layer bypass can't put
-- the catalog/orders into an invalid state.
--
-- Safe against existing data: application-layer validation (@Min, @PositiveOrZero)
-- has enforced these invariants on every write path since the tables were created,
-- so no existing row is expected to violate any of these. Each ADD CONSTRAINT will
-- fail loudly (migration aborts) rather than silently if that assumption is wrong
-- for a given deployment's data — which is the correct failure mode here.

alter table products add constraint chk_products_stock check (stock_quantity >= 0);
alter table products add constraint chk_products_price check (price >= 0);

alter table cart_items add constraint chk_cart_items_qty check (quantity > 0);
alter table cart_items add constraint chk_cart_items_price check (unit_price >= 0);

alter table order_items add constraint chk_order_items_qty check (quantity > 0);
alter table order_items add constraint chk_order_items_price check (unit_price >= 0);

alter table coupons add constraint chk_coupons_redeemed check (times_redeemed >= 0);

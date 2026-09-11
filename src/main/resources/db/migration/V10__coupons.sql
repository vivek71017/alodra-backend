create table coupons (
    id uuid primary key,
    code varchar(40) not null unique,
    discount_type varchar(16) not null,
    discount_value numeric(10,2) not null,
    min_order_amount numeric(10,2),
    max_redemptions integer,
    times_redeemed integer not null default 0,
    expires_at timestamptz,
    active boolean not null default true,
    created_at timestamptz not null
);

alter table orders add column coupon_code varchar(40);
alter table orders add column discount_amount numeric(10,2) not null default 0;
-- Backfill total = subtotal for any pre-existing rows (none in a fresh install, but
-- keeps this migration safe to run against a database that already has order history).
alter table orders add column total numeric(10,2);
update orders set total = subtotal where total is null;
alter table orders alter column total set not null;

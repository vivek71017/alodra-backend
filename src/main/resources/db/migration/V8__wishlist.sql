create table wishlist_items (
    id uuid primary key,
    user_id uuid not null references users(id) on delete cascade,
    product_id uuid not null,
    created_at timestamptz not null,
    constraint uq_wishlist_user_product unique (user_id, product_id)
);
create index idx_wishlist_user on wishlist_items (user_id);

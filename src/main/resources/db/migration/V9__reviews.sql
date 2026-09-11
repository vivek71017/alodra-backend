create table reviews (
    id uuid primary key,
    product_id uuid not null,
    user_id uuid not null references users(id) on delete cascade,
    reviewer_label varchar(60) not null,
    rating integer not null,
    comment varchar(1000),
    verified_purchase boolean not null default false,
    created_at timestamptz not null,
    constraint uq_review_user_product unique (user_id, product_id),
    constraint chk_review_rating check (rating between 1 and 5)
);
create index idx_reviews_product on reviews (product_id);

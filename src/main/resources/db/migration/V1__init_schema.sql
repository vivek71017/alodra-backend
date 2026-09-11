create table products (
    id uuid primary key,
    slug varchar(160) not null unique,
    name varchar(160) not null,
    category varchar(32) not null,
    active_ingredient varchar(120),
    active_percentage varchar(16),
    description varchar(500),
    price numeric(10,2) not null,
    stock_quantity integer not null default 0,
    image_url varchar(500),
    active boolean not null default true,
    created_at timestamptz not null,
    updated_at timestamptz not null
);
create index idx_products_category on products (category);

create table carts (
    id uuid primary key,
    owner_id uuid,
    session_id varchar(64),
    created_at timestamptz not null,
    updated_at timestamptz not null
);
create index idx_carts_owner on carts (owner_id);
create index idx_carts_session on carts (session_id);

create table cart_items (
    id uuid primary key,
    cart_id uuid not null references carts(id) on delete cascade,
    product_id uuid not null,
    quantity integer not null,
    unit_price numeric(10,2) not null,
    constraint uq_cart_product unique (cart_id, product_id)
);

create table orders (
    id uuid primary key,
    user_id uuid not null references users(id),
    status varchar(20) not null,
    subtotal numeric(10,2) not null,
    recipient_name varchar(120) not null,
    phone varchar(20) not null,
    line1 varchar(200) not null,
    line2 varchar(200),
    city varchar(100) not null,
    state varchar(100) not null,
    postal_code varchar(20) not null,
    country varchar(2) not null,
    created_at timestamptz not null,
    updated_at timestamptz not null
);
create index idx_orders_user on orders (user_id);
create index idx_orders_status on orders (status);

create table order_items (
    id uuid primary key,
    order_id uuid not null references orders(id) on delete cascade,
    product_id uuid not null,
    product_name varchar(160) not null,
    unit_price numeric(10,2) not null,
    quantity integer not null
);
create index idx_order_items_order on order_items (order_id);

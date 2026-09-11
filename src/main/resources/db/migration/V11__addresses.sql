create table addresses (
    id uuid primary key,
    user_id uuid not null references users(id) on delete cascade,
    label varchar(40),
    recipient_name varchar(120) not null,
    phone varchar(20) not null,
    line1 varchar(200) not null,
    line2 varchar(200),
    city varchar(100) not null,
    state varchar(100) not null,
    postal_code varchar(20) not null,
    country varchar(2) not null,
    is_default boolean not null default false,
    created_at timestamptz not null
);
create index idx_addresses_user on addresses (user_id);

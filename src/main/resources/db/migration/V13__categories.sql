create table categories (
    id uuid primary key,
    slug varchar(60) not null unique,
    name varchar(80) not null,
    description varchar(500),
    image_url varchar(500),
    display_order integer not null default 0,
    active boolean not null default true,
    created_at timestamptz not null,
    updated_at timestamptz not null
);

-- Fixed UUIDs so this same migration can seed the 4 existing categories and backfill
-- products.category_id from the old enum column in one pass.
insert into categories (id, slug, name, display_order, active, created_at, updated_at) values
('a0000000-0000-0000-0000-000000000001', 'facewash', 'Facewash', 1, true, now(), now()),
('a0000000-0000-0000-0000-000000000002', 'sunscreen', 'Sunscreen', 2, true, now(), now()),
('a0000000-0000-0000-0000-000000000003', 'lotion', 'Lotion', 3, true, now(), now()),
('a0000000-0000-0000-0000-000000000004', 'moisturizer', 'Moisturizer', 4, true, now(), now());

alter table products add column category_id uuid;

update products set category_id = case category
    when 'FACEWASH' then 'a0000000-0000-0000-0000-000000000001'::uuid
    when 'SUNSCREEN' then 'a0000000-0000-0000-0000-000000000002'::uuid
    when 'LOTION' then 'a0000000-0000-0000-0000-000000000003'::uuid
    when 'MOISTURIZER' then 'a0000000-0000-0000-0000-000000000004'::uuid
end;

alter table products alter column category_id set not null;
alter table products add constraint fk_products_category foreign key (category_id) references categories(id);

drop index if exists idx_products_category;
alter table products drop column category;
create index idx_products_category on products (category_id);

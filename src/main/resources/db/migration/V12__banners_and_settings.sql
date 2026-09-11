create table banners (
    id uuid primary key,
    title varchar(160) not null,
    subtitle varchar(300),
    image_url varchar(500) not null,
    link_url varchar(500),
    display_order integer not null default 0,
    active boolean not null default true,
    created_at timestamptz not null
);
create index idx_banners_active_order on banners (active, display_order);

create table app_settings (
    key varchar(60) primary key,
    category varchar(20) not null,
    value varchar(500),
    updated_at timestamptz not null
);
create index idx_app_settings_category on app_settings (category);

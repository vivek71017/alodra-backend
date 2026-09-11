create table users (
    id uuid primary key,
    email varchar(254) not null unique,
    password_hash varchar(100) not null,
    role varchar(16) not null,
    enabled boolean not null default true,
    email_verified boolean not null default false,
    failed_login_attempts integer not null default 0,
    locked_until timestamptz,
    reset_token_hash varchar(64),
    reset_token_expires_at timestamptz,
    created_at timestamptz not null,
    updated_at timestamptz not null
);
create index idx_users_reset_token on users (reset_token_hash);

create table refresh_tokens (
    id uuid primary key,
    user_id uuid not null references users(id) on delete cascade,
    token_hash varchar(64) not null unique,
    expires_at timestamptz not null,
    revoked boolean not null default false,
    created_at timestamptz not null
);
create index idx_refresh_tokens_user on refresh_tokens (user_id);

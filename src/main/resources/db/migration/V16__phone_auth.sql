-- Adds passwordless phone+OTP authentication as an additional login method
-- alongside the existing email+password flow (both remain supported).
--
-- Safe against existing data: every row today has email+password_hash set,
-- so relaxing these to nullable does not affect any existing user. The new
-- chk_users_identity constraint ensures a row can never end up with neither
-- identifier, which the application layer also enforces at registration.

alter table users alter column email drop not null;
alter table users alter column password_hash drop not null;

alter table users add column phone varchar(20);

-- Partial unique index: enforces uniqueness only where phone is set, mirroring
-- how a plain unique index already treats multiple NULL emails as non-conflicting.
create unique index idx_users_phone on users (phone) where phone is not null;

alter table users add constraint chk_users_identity
    check (email is not null or phone is not null);

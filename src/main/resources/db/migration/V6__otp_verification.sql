alter table users add column otp_hash varchar(64);
alter table users add column otp_expires_at timestamptz;
alter table users add column otp_attempts integer not null default 0;

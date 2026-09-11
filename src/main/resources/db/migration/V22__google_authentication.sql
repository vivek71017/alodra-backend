-- Phase 8: Google Sign-In. Adds exactly one new column — no separate "auth_provider"
-- enum/flag column. Every existing identifier on this table already works this way:
-- a non-null email means "this account can log in with email", a non-null phone means
-- "this account can log in with phone" (V16). google_subject_id follows the same
-- pattern — a non-null value means "this account can log in with Google" — so a user
-- can have any combination of email/phone/google_subject_id set at once (e.g. an
-- existing email+password user who later also signs in with Google using the same,
-- already-verified email gets this column filled in on their EXISTING row, not a
-- second account). See AuthService's Google login method for the exact linking rule.
--
-- google_subject_id stores Google's "sub" claim (a stable, Google-assigned identifier
-- for the account) rather than the Google email — email addresses can be changed by
-- the user on Google's side; sub cannot. It is deliberately NOT reused as this table's
-- primary key or unique business key elsewhere; it is only ever looked up by this exact
-- column, mirroring how phone/email are each looked up by their own column.
--
-- No Google access/refresh token is stored anywhere — this codebase only ever verifies
-- a short-lived Google ID token presented by the frontend and then issues its own
-- existing application JWT; there is nothing from Google to persist token-wise.
alter table users add column google_subject_id varchar(255);

-- Partial unique index — same reasoning as idx_users_phone (V16): only enforce
-- uniqueness where the column is actually set, so the many existing rows with a null
-- google_subject_id don't conflict with each other.
create unique index idx_users_google_subject_id on users (google_subject_id) where google_subject_id is not null;

-- No change to chk_users_identity (V16, "email is not null or phone is not null") —
-- every Google-authenticated user (new or linked) always has a non-null email (Google
-- always supplies one), so the existing constraint is already satisfied without
-- modification.

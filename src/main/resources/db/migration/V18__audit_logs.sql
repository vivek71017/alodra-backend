-- Append-only admin audit trail. No update/delete path exists anywhere in the
-- application for this table by design — see AuditLogRepository (no delete/update
-- query methods) and AuditLogController (GET-only). created_at has no matching
-- updated_at because rows are never modified after insert.
--
-- admin_user_id intentionally has no foreign key to users(id): an admin account could
-- theoretically be deleted later (no such feature exists today, but nothing should
-- block adding one) without that cascading into deleting or orphan-breaking historical
-- audit records — the audit trail must outlive the account that generated it.

create table audit_logs (
    id uuid primary key,
    admin_user_id uuid not null,
    action varchar(64) not null,
    target_type varchar(32) not null,
    target_id varchar(64),
    before_data text,
    after_data text,
    reason varchar(500),
    ip_address varchar(45),
    created_at timestamptz not null
);

-- Every admin-facing filter this phase implements (action, target type, admin, date
-- range, target id) gets its own index — these are the only query shapes the read API
-- supports, and audit tables can grow large, so unindexed filters would degrade badly.
create index idx_audit_logs_admin_user on audit_logs (admin_user_id);
create index idx_audit_logs_action on audit_logs (action);
create index idx_audit_logs_target on audit_logs (target_type, target_id);
create index idx_audit_logs_created_at on audit_logs (created_at desc);

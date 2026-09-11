-- Phase 4: real Razorpay refund workflow.
--
-- razorpay_payment_id was never persisted before this migration — Order only stored
-- razorpay_order_id. Razorpay's refund API needs the payment id, not the order id, so
-- this is a necessary addition, not an optional enhancement. Nullable because existing
-- orders predate this column; PaymentService/RefundService resolve it lazily for those
-- (see RefundService's payment-id-resolution fallback) rather than backfilling here —
-- backfilling would need a live Razorpay API call per historical order, which does not
-- belong in a schema migration.
alter table orders add column razorpay_payment_id varchar(255);

-- Append-mostly (not fully append-only like audit_logs — a REQUESTED row is legitimately
-- updated to SUCCEEDED/PROCESSING/FAILED as the refund resolves; nothing ever deletes a
-- row or reverts a terminal status). See RefundService for the exact state machine.
create table refunds (
    id uuid primary key,
    order_id uuid not null references orders(id),
    razorpay_payment_id varchar(255) not null,
    razorpay_refund_id varchar(255),
    amount numeric(10, 2) not null check (amount > 0),
    currency varchar(3) not null default 'INR',
    status varchar(16) not null,
    reason varchar(500),
    failure_reason varchar(500),
    created_at timestamptz not null,
    updated_at timestamptz not null
);

create index idx_refunds_order on refunds (order_id);

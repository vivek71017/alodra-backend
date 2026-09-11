-- Stripe support removed by business decision (Razorpay only). payment_intent_id was
-- Stripe-specific; payment_provider is now redundant with a single gateway.
alter table orders drop column if exists payment_intent_id;
alter table orders drop column if exists payment_provider;

alter table orders add column payment_intent_id varchar(255);
create unique index idx_orders_payment_intent on orders (payment_intent_id) where payment_intent_id is not null;

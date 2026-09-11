alter table orders add column razorpay_order_id varchar(255);
alter table orders add column payment_provider varchar(20);
create unique index idx_orders_razorpay_order on orders (razorpay_order_id) where razorpay_order_id is not null;

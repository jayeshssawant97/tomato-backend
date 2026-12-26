-- Runs at every startup, after Hibernate has created the tables.
-- The last line of defence: Postgres itself refuses a second live offer for an order,
-- so two riders can never hold the same one. JPA annotations cannot express "where".
create unique index if not exists uk_offer_live_per_order
    on offers (order_id) where status in ('PENDING', 'ACCEPTED');

-- Recent orders of one person (support), and of everyone (delay report)
create index if not exists ix_order_customer on orders (customer_id, placed_at);
create index if not exists ix_order_restaurant on orders (restaurant_id, placed_at);
create index if not exists ix_order_rider on orders (rider_id, placed_at);
create index if not exists ix_order_placed on orders (placed_at);

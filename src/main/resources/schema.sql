-- Runs at every startup, after Hibernate has created the tables.
-- The last line of defence: Postgres itself refuses a second live offer for an order,
-- so two riders can never hold the same one. JPA annotations cannot express "where".
create unique index if not exists uk_offer_live_per_order
    on offers (order_id) where status in ('PENDING', 'ACCEPTED');
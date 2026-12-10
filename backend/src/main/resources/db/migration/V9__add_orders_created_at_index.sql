-- The admin order list shows the newest orders first (created_at, then id as a tie-breaker); this index lets it
-- read just the requested page in that order instead of sorting every order.
CREATE INDEX idx_orders_created_at_id ON orders (created_at DESC, id DESC);

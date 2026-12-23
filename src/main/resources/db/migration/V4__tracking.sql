ALTER TABLE orders
  ADD COLUMN assigned_at DATETIME(3),
  ADD KEY orders_by_time (created_at);

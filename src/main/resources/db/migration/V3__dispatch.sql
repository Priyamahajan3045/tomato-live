-- The dispatch queue. A job is added in the same transaction that makes the order READY.
CREATE TABLE dispatch_jobs (
  order_id CHAR(36) PRIMARY KEY,
  run_at DATETIME(3) NOT NULL,
  KEY dispatch_due (run_at)
);

-- Last known positions, written in batches so that a restart does not lose them.
CREATE TABLE rider_locations (
  rider_id CHAR(36) PRIMARY KEY,
  lat DOUBLE NOT NULL,
  lng DOUBLE NOT NULL,
  seen_at_ms BIGINT NOT NULL
);

CREATE TABLE users (
  id CHAR(36) PRIMARY KEY,
  role VARCHAR(20) NOT NULL,
  name VARCHAR(100) NOT NULL,
  email VARCHAR(190) UNIQUE,
  password_hash VARCHAR(100),
  lat DOUBLE,
  lng DOUBLE,
  CHECK (role IN ('CUSTOMER','RESTAURANT','RIDER','ADMIN'))
);

CREATE TABLE riders (
  id CHAR(36) PRIMARY KEY,
  capacity INT NOT NULL DEFAULT 2,
  active_count INT NOT NULL DEFAULT 0,
  FOREIGN KEY (id) REFERENCES users(id),
  CHECK (capacity > 0),
  CHECK (active_count >= 0 AND active_count <= capacity)
);

CREATE TABLE orders (
  id CHAR(36) PRIMARY KEY,
  customer_id CHAR(36) NOT NULL,
  restaurant_id CHAR(36) NOT NULL,
  rider_id CHAR(36),
  status VARCHAR(20) NOT NULL DEFAULT 'PLACED',
  paid BOOLEAN NOT NULL DEFAULT FALSE,
  total DECIMAL(10,2) NOT NULL,
  items JSON NOT NULL,
  drop_lat DOUBLE NOT NULL,
  drop_lng DOUBLE NOT NULL,
  idempotency_key VARCHAR(190) NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  accepted_at DATETIME(3),
  ready_at DATETIME(3),
  picked_up_at DATETIME(3),
  delivered_at DATETIME(3),
  UNIQUE KEY one_order_per_key (customer_id, idempotency_key),
  FOREIGN KEY (customer_id) REFERENCES users(id),
  FOREIGN KEY (restaurant_id) REFERENCES users(id),
  FOREIGN KEY (rider_id) REFERENCES riders(id),
  CHECK (total > 0),
  CHECK (status IN ('PLACED','ACCEPTED','READY','PICKED_UP','DELIVERED','CANCELLED'))
);

CREATE TABLE offers (
  id CHAR(36) PRIMARY KEY,
  order_id CHAR(36) NOT NULL,
  rider_id CHAR(36) NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
  expires_at DATETIME(3) NOT NULL,
  live_order_id CHAR(36) GENERATED ALWAYS AS
    (CASE WHEN status IN ('PENDING','ACCEPTED') THEN order_id END) STORED,
  UNIQUE KEY one_live_offer (live_order_id),
  KEY offers_by_rider (rider_id, status),
  FOREIGN KEY (order_id) REFERENCES orders(id),
  FOREIGN KEY (rider_id) REFERENCES riders(id),
  CHECK (status IN ('PENDING','ACCEPTED','EXPIRED','CANCELLED'))
);

CREATE TABLE payment_events (
  id VARCHAR(190) PRIMARY KEY,
  order_id CHAR(36) NOT NULL,
  received_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  FOREIGN KEY (order_id) REFERENCES orders(id)
);

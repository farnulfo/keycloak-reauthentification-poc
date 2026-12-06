CREATE TABLE IF NOT EXISTS orders (
  id UUID PRIMARY KEY,
  subject VARCHAR(255) NOT NULL,
  account VARCHAR(32) NOT NULL,
  symbol VARCHAR(16) NOT NULL,
  side VARCHAR(8) NOT NULL,
  quantity INT NOT NULL,
  order_type VARCHAR(8) NOT NULL,
  limit_price DECIMAL(12,2),
  estimate DECIMAL(16,2) NOT NULL,
  status VARCHAR(32) NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL,
  expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
  state VARCHAR(64) UNIQUE,
  nonce VARCHAR(64),
  verifier VARCHAR(64),
  callback_at TIMESTAMP WITH TIME ZONE,
  auth_time TIMESTAMP WITH TIME ZONE,
  acr VARCHAR(255),
  identity_ok BOOLEAN,
  nonce_ok BOOLEAN,
  freshness_ok BOOLEAN,
  submitted_at TIMESTAMP WITH TIME ZONE
);
CREATE INDEX IF NOT EXISTS orders_subject ON orders(subject);
CREATE TABLE IF NOT EXISTS simulated_submissions (
  order_id UUID PRIMARY KEY REFERENCES orders(id),
  submitted_at TIMESTAMP WITH TIME ZONE NOT NULL
);

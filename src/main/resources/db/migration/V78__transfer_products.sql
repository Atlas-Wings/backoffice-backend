-- Transfer products (design/transfer-product/backend-contract.md, owner 2026-12-24). A product is a DAY_TRIP (every
-- product so far, the transfer form's system product too) or a TRANSFER. A transfer keeps its own fields in
-- "transfer" (kind, route, car class prices, rules, short description); the day-trip columns get empty values.
ALTER TABLE products ADD COLUMN type VARCHAR(10) NOT NULL DEFAULT 'DAY_TRIP';
ALTER TABLE products ADD COLUMN transfer JSONB;
ALTER TABLE products ADD CONSTRAINT products_type_check CHECK (type IN ('DAY_TRIP', 'TRANSFER'));
ALTER TABLE products ADD CONSTRAINT products_transfer_check CHECK ((type = 'TRANSFER') = (transfer IS NOT NULL));
CREATE INDEX products_type_idx ON products (type);

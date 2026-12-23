-- Batch 19 (owner, 2026-12-23, design/batch-19/safety-section-contract.md): the "Safety" items of an option
-- (booster seat, child seat: on/off, price, limit, order) live in the product's options JSON (people-free, no
-- column). A booking keeps the items chosen as a copy [{kind, name, quantity, unitPrice, amount}], part of its total.
ALTER TABLE bookings ADD COLUMN safety JSONB;

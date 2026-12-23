-- Batch 20 (owner, 2026-12-23, design/batch-20/custom-price-contract.md): staff may agree a price with the client.
-- {total, deposit (null = the deposit rule), computedTotal (the lines), setBy, setByName, setAt}; the booking's
-- total is the agreed one while it is set.
ALTER TABLE bookings ADD COLUMN custom_price JSONB;

-- Trust signals (owner, 2026-12-11): licensed_driver, air_conditioned and small_group are removed from the
-- list. Products that had them on lose them (no action log entry per product).
UPDATE products
SET trust_signals = trust_signals - 'licensed_driver' - 'air_conditioned' - 'small_group'
WHERE trust_signals ?| ARRAY['licensed_driver', 'air_conditioned', 'small_group'];

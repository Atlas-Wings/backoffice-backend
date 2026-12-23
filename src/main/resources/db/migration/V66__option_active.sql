-- Batch 17 (owner, 2026-12-23): each product option can be turned off (not on the booking form; bookings already made
-- stay). Every existing option is on.
UPDATE products p
SET options = (
    SELECT jsonb_agg(CASE WHEN t.o ? 'active' THEN t.o ELSE t.o || '{"active": true}'::jsonb END ORDER BY t.n)
    FROM jsonb_array_elements(p.options) WITH ORDINALITY AS t(o, n))
WHERE jsonb_typeof(p.options) = 'array' AND jsonb_array_length(p.options) > 0;

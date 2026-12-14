-- Batch 6 (owner, 2026-12-13).
-- 1. Perks per option: options[i].perkIds. Existing options keep every perk of their product (as before).
UPDATE products p
SET options = (SELECT jsonb_agg(CASE WHEN t.o ? 'perkIds' THEN t.o
                                     ELSE t.o || jsonb_build_object('perkIds',
                                          (SELECT coalesce(jsonb_agg(e -> 'id' ORDER BY m), '[]'::jsonb)
                                           FROM jsonb_array_elements(p.extras) WITH ORDINALITY AS x(e, m)
                                           WHERE e -> 'id' IS NOT NULL AND jsonb_typeof(e -> 'id') = 'string'))
                                END ORDER BY t.n)
               FROM jsonb_array_elements(p.options) WITH ORDINALITY AS t(o, n))
WHERE jsonb_typeof(p.options) = 'array' AND jsonb_array_length(p.options) > 0;

-- 2. Price by vehicle: a vehicle class gets its capacity (max passengers). Existing classes: null until filled.
ALTER TABLE vehicle_classes ADD COLUMN capacity INTEGER;
ALTER TABLE vehicle_classes ADD CONSTRAINT vehicle_classes_capacity_ck CHECK (capacity BETWEEN 1 AND 60);

-- 4. Open hours: bookings of an option in "open" mode have no start time.
ALTER TABLE bookings ALTER COLUMN start_time DROP NOT NULL;

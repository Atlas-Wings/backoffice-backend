-- Batch 15 (owner, 2026-12-22): by seat keeps one rule only, ALL_SEATS (the range holding the seat count prices
-- every seat). "Step by step" (STEPPED) is removed: those options become ALL_SEATS, their ranges stay as they are.
-- Stored bookings and their price lines never change. Travelers price ranges (people.priceRanges) need no change.
UPDATE products p
SET options = (
    SELECT jsonb_agg(
        CASE
            WHEN t.o -> 'people' ->> 'seatRule' = 'STEPPED'
                THEN jsonb_set(t.o, '{people,seatRule}', '"ALL_SEATS"')
            ELSE t.o
        END ORDER BY t.n)
    FROM jsonb_array_elements(p.options) WITH ORDINALITY AS t(o, n))
WHERE jsonb_typeof(p.options) = 'array' AND jsonb_array_length(p.options) > 0
  AND p.options @> '[{"people": {"seatRule": "STEPPED"}}]';

-- Batch 12: a product add-on (extra) can be required: always added to a public booking. Only per person / per group;
-- an included one is part of the trip already. Existing add-ons are not required.
UPDATE products
SET extras = (SELECT jsonb_agg(CASE WHEN e ? 'required' THEN e ELSE e || '{"required": false}' END ORDER BY t.n)
              FROM jsonb_array_elements(extras) WITH ORDINALITY AS t(e, n))
WHERE jsonb_typeof(extras) = 'array' AND jsonb_array_length(extras) > 0;

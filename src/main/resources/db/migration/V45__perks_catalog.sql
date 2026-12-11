-- Perks redesign (design/perks): the "meal" type is removed. Meal perks become Food & drinks / Lunch,
-- keeping their id, name, pricing and price (the owner can remove or change them). Other perks get item null.
-- Nothing is deleted; bookings keep their stored lines.
UPDATE products p
SET extras = (SELECT jsonb_agg(CASE WHEN t.e ->> 'type' = 'meal'
                                    THEN t.e || '{"type":"food_drinks","item":"lunch"}'::jsonb
                                    WHEN t.e -> 'item' IS NOT NULL THEN t.e
                                    ELSE t.e || '{"item":null}'::jsonb END ORDER BY t.n)
              FROM jsonb_array_elements(p.extras) WITH ORDINALITY AS t(e, n))
WHERE jsonb_typeof(p.extras) = 'array' AND jsonb_array_length(p.extras) > 0;

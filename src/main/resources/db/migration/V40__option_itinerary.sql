-- Option itinerary (design/option-itinerary): ordered stops and a road route made by the server (OSRM, or
-- straight lines when it fails). Existing options get no stops and no route.
UPDATE products
SET options = (SELECT jsonb_agg(CASE WHEN o ? 'itinerary' THEN o
                                     ELSE o || '{"itinerary": {"stops": [], "route": null}}' END ORDER BY t.n)
               FROM jsonb_array_elements(options) WITH ORDINALITY AS t(o, n))
WHERE jsonb_array_length(options) > 0;

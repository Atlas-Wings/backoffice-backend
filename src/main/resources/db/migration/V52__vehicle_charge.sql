-- Batch 10 (owner, 2026-12-14): by-vehicle options say how the price counts: VEHICLE (the whole vehicle, the way
-- they always worked) or SEAT (one seat, x the people). Every existing by-vehicle option gets VEHICLE.
UPDATE products p
SET options = (SELECT jsonb_agg(CASE WHEN t.o -> 'people' ->> 'mode' = 'byVehicle'
                                          AND NOT (t.o -> 'people' ? 'vehicleCharge')
                                     THEN jsonb_set(t.o, '{people,vehicleCharge}', '"VEHICLE"')
                                     ELSE t.o END ORDER BY t.n)
               FROM jsonb_array_elements(p.options) WITH ORDINALITY AS t(o, n))
WHERE jsonb_typeof(p.options) = 'array' AND jsonb_array_length(p.options) > 0;

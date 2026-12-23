-- Batch 18 (owner, 2026-12-23, design/batch-18/vehicle-ranges-contract.md): one "By vehicle" pricing with people
-- ranges per vehicle (from..to people → one price for the whole vehicle). Totals do not change:
-- - byVehicle: each vehicle gets one range 1..capacity at its price;
-- - bySeat (ALL_SEATS, n × the seat price of the range holding n): mode byVehicle, ONE range per vehicle 1..last
--   seat at today's full-vehicle total (last seat × the seat price of the range holding it; oldPrice likewise when
--   set). Owner, 2026-12-23: he splits it into group sizes himself. seatRanges and seatRule go.
-- The vehicle's price = its cheapest range; the option's prices (one per vehicle) follow. Bookings never change.
WITH v AS (
    SELECT p.id AS product_id, t.n AS option_n, t.o AS option, v.n AS vehicle_n, v.row AS vehicle,
           vc.capacity
    FROM products p
    CROSS JOIN LATERAL jsonb_array_elements(p.options) WITH ORDINALITY AS t(o, n)
    CROSS JOIN LATERAL jsonb_array_elements(t.o -> 'people' -> 'vehicles') WITH ORDINALITY AS v(row, n)
    LEFT JOIN vehicle_classes vc ON vc.id::text = v.row ->> 'vehicleClassId'
    WHERE jsonb_typeof(p.options) = 'array' AND t.o -> 'people' ->> 'mode' IN ('byVehicle', 'bySeat')
      AND jsonb_typeof(t.o -> 'people' -> 'vehicles') = 'array'),
ranged AS (
    SELECT v.product_id, v.option_n, v.vehicle_n,
           CASE
               WHEN v.option -> 'people' ->> 'mode' = 'bySeat' THEN (
                   SELECT jsonb_build_array(jsonb_build_object(
                              'from', 1, 'to', l.last,
                              'price', round(l.last * (r.range ->> 'price')::numeric, 2),
                              'oldPrice', CASE WHEN r.range -> 'oldPrice' IS NULL OR r.range -> 'oldPrice' = 'null'::jsonb
                                               THEN NULL ELSE round(l.last * (r.range ->> 'oldPrice')::numeric, 2) END))
                   FROM (SELECT max((x ->> 'to')::int) AS last
                         FROM jsonb_array_elements(v.vehicle -> 'seatRanges') x) l
                   JOIN LATERAL (SELECT x AS range FROM jsonb_array_elements(v.vehicle -> 'seatRanges') x
                                 WHERE l.last BETWEEN (x ->> 'from')::int AND (x ->> 'to')::int LIMIT 1) r ON true)
               WHEN v.vehicle ? 'priceRanges' THEN v.vehicle -> 'priceRanges'
               ELSE jsonb_build_array(jsonb_build_object(
                        'from', 1,
                        'to', greatest(1, coalesce(v.capacity, (v.vehicle ->> 'maxPeople')::int, 1)),
                        'price', v.vehicle -> 'price', 'oldPrice', NULL))
           END AS ranges,
           v.vehicle
    FROM v),
vrows AS (
    SELECT r.product_id, r.option_n,
           jsonb_agg(((r.vehicle - 'seatRanges') - 'priceRanges') || jsonb_build_object(
                         'priceRanges', coalesce(r.ranges, '[]'::jsonb),
                         'price', coalesce((SELECT to_jsonb(min((x ->> 'price')::numeric))
                                            FROM jsonb_array_elements(r.ranges) x), r.vehicle -> 'price'))
                     ORDER BY r.vehicle_n) AS vehicles
    FROM ranged r
    GROUP BY r.product_id, r.option_n)
UPDATE products p
SET options = (
    SELECT jsonb_agg(
        CASE WHEN rw.vehicles IS NULL THEN t.o
             ELSE jsonb_set(
                      jsonb_set(t.o, '{people}',
                                ((t.o -> 'people') - 'seatRule') || jsonb_build_object('mode', 'byVehicle',
                                                                                       'vehicles', rw.vehicles)),
                      '{prices}',
                      coalesce((SELECT jsonb_agg(jsonb_build_object('peopleType', x ->> 'vehicleClassId',
                                                                    'price', x -> 'price', 'oldPrice', NULL)
                                                 ORDER BY (x ->> 'price')::numeric)
                                FROM jsonb_array_elements(rw.vehicles) x WHERE x ->> 'price' IS NOT NULL), '[]'::jsonb))
        END ORDER BY t.n)
    FROM jsonb_array_elements(p.options) WITH ORDINALITY AS t(o, n)
    LEFT JOIN vrows rw ON rw.product_id = p.id AND rw.option_n = t.n)
WHERE p.id IN (SELECT product_id FROM vrows);

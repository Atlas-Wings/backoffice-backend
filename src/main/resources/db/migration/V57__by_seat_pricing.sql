-- Batch 13 (owner, 2026-12-22): a 4th people mode "bySeat" (seat price ranges per vehicle, seatRule ALL_SEATS or
-- STEPPED). byVehicle is whole-vehicle only now: every byVehicle option charged per SEAT becomes bySeat with, per
-- vehicle, one range 1..(class capacity) at its per-seat price, seatRule ALL_SEATS. Every other option just loses
-- vehicleCharge. Stored bookings and their price lines never change.
UPDATE products p
SET options = (
    SELECT jsonb_agg(
        CASE
            WHEN t.o -> 'people' ->> 'mode' = 'byVehicle' AND t.o -> 'people' ->> 'vehicleCharge' = 'SEAT' THEN
                jsonb_set(t.o, '{people}',
                    ((t.o -> 'people') - 'vehicleCharge')
                    || jsonb_build_object(
                        'mode', 'bySeat',
                        'seatRule', 'ALL_SEATS',
                        'vehicles', coalesce((
                            SELECT jsonb_agg(v.row || jsonb_build_object('seatRanges', jsonb_build_array(
                                jsonb_build_object(
                                    'from', 1,
                                    'to', greatest(1, coalesce(vc.capacity, (v.row ->> 'maxPeople')::int, 1)),
                                    'price', v.row -> 'price',
                                    'oldPrice', NULL))) ORDER BY v.n)
                            FROM jsonb_array_elements(t.o -> 'people' -> 'vehicles') WITH ORDINALITY AS v(row, n)
                            LEFT JOIN vehicle_classes vc ON vc.id::text = v.row ->> 'vehicleClassId'), '[]'::jsonb)))
            WHEN t.o -> 'people' ? 'vehicleCharge' THEN
                jsonb_set(t.o, '{people}', (t.o -> 'people') - 'vehicleCharge')
            ELSE t.o
        END ORDER BY t.n)
    FROM jsonb_array_elements(p.options) WITH ORDINALITY AS t(o, n))
WHERE jsonb_typeof(p.options) = 'array' AND jsonb_array_length(p.options) > 0;

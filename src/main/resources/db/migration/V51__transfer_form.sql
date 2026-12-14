-- Transfer form (design/transfer-form/api-contract.md, owner-approved 2026-12-14).
-- 1. Vehicle classes: max bags (the photo is the class cover image).
ALTER TABLE vehicle_classes ADD COLUMN max_bags INTEGER;
ALTER TABLE vehicle_classes ADD CONSTRAINT vehicle_classes_max_bags_ck CHECK (max_bags BETWEEN 0 AND 60);

-- 2. The transfer settings: one row, the form starts OFF (RAK + CMN, a 40 km Marrakech area pre-filled).
CREATE TABLE transfer_settings (
    id         SMALLINT     PRIMARY KEY,
    settings   JSONB        NOT NULL,
    updated_at TIMESTAMPTZ  NOT NULL,
    updated_by UUID         REFERENCES users (id) ON DELETE SET NULL,
    CONSTRAINT transfer_settings_one_row_ck CHECK (id = 1)
);
INSERT INTO transfer_settings (id, settings, updated_at) VALUES (1, '{"version": 1, "general": {"active": false, "offMessage": "Transfers are paused for now. Please contact us on WhatsApp.", "types": {"airport": true, "cityToCity": true, "inCity": true, "golf": true}, "roundTrip": true, "roundTripDiscountPercent": 0, "roundingStep": 1}, "window": {"minNoticeHours": 6, "maxMonthsAhead": 12, "serviceHours": {"from": "00:00", "to": "23:59"}}, "places": {"airports": [{"id": "5b000000-0000-4000-8000-000000000001", "code": "RAK", "name": "Marrakech Menara Airport", "lat": 31.6069, "lng": -8.0363, "fee": 0}, {"id": "5b000000-0000-4000-8000-000000000002", "code": "CMN", "name": "Casablanca Mohammed V Airport", "lat": 33.3675, "lng": -7.5898, "fee": 0}], "golfCourses": [], "serviceArea": [{"id": "5c000000-0000-4000-8000-000000000001", "name": "Marrakech", "lat": 31.6295, "lng": -7.9811, "radiusKm": 40}], "inCityMaxKm": 25}, "prices": [], "night": {"enabled": false, "from": "22:00", "to": "06:00", "type": "percent", "value": 20}, "extras": [], "rules": {"flightRequiredForAirportPickup": true, "freeCancellationHours": 24}, "texts": {"trustLine": "Fixed price · Free cancellation · Meet & greet · Licensed drivers", "intro": "", "infoBox": "", "thankYou": "", "termsLegalPageId": null}}'::jsonb, now());

-- 3. The system product "Transfer" (hidden; its bookings come from the transfer form), in a "Transfers" category
--    that uses the transfer form (an existing category named Transfers is reused).
ALTER TABLE products ADD COLUMN system_key VARCHAR(20);
CREATE UNIQUE INDEX products_system_key_uk ON products (system_key) WHERE system_key IS NOT NULL;

INSERT INTO booking_forms (key, name, description, active, position, url)
VALUES ('transfer', 'Transfer form', '', TRUE, coalesce((SELECT max(position) FROM booking_forms), 0) + 1,
        'https://transfer.atlaswings.ma')
ON CONFLICT (key) DO NOTHING;

INSERT INTO categories (id, name, description, display_order, active, parent_id, booking_form_key, created_at, updated_at)
SELECT '5d000000-0000-4000-8000-000000000001', 'Transfers', 'Airport, city and golf transfers (transfer form).',
       coalesce((SELECT max(display_order) FROM categories WHERE parent_id IS NULL), 0) + 1, TRUE, NULL, 'transfer',
       now(), now()
WHERE NOT EXISTS (SELECT 1 FROM categories WHERE lower(name) = 'transfers');

INSERT INTO products (id, name, category_id, overview, description, highlights, included, not_included, need_to_know,
                      trust_signals, people_types, options, free_cancellation_hours, pickup, min_people, max_people,
                      seats_per_day, price_from, price_from_old_price, payment, extras, active, created_at, updated_at,
                      slug, system_key)
VALUES ('5e000000-0000-4000-8000-000000000001', 'Transfer',
        (SELECT id FROM categories WHERE lower(name) = 'transfers' ORDER BY created_at LIMIT 1),
        'Bookings from the transfer form (system product).', NULL, '[]', '[]', '[]',
        '{"whatToBring":[],"notAllowed":[],"accessibility":[],"additionalInfo":[]}', '[]', '[]',
        '[{"id": "5a000000-0000-4000-8000-000000000001", "name": "Airport transfer", "description": null, "durationMinutes": null, "startTimes": [], "included": [], "notIncluded": [], "prices": [{"peopleType": "traveler", "price": 0.0, "oldPrice": null}], "pickup": {"mode": "none", "note": null, "places": [], "center": null, "rings": []}, "capacity": {"minPeople": 1, "maxPeople": 60, "seatsPerDay": null}, "guide": {"provided": false, "type": null, "languages": [], "otherLanguage": null, "included": null, "price": null}, "dropoff": {"mode": "none", "place": null, "address": null}, "privacy": "private", "itinerary": null, "schedule": {"weekdays": ["mon", "tue", "wed", "thu", "fri", "sat", "sun"], "mode": "open", "times": [], "windows": [{"from": "00:00", "to": "23:59"}], "everyMinutes": null}, "people": {"mode": "travelers", "types": [], "vehicles": []}, "perkIds": []}, {"id": "5a000000-0000-4000-8000-000000000002", "name": "City to city", "description": null, "durationMinutes": null, "startTimes": [], "included": [], "notIncluded": [], "prices": [{"peopleType": "traveler", "price": 0.0, "oldPrice": null}], "pickup": {"mode": "none", "note": null, "places": [], "center": null, "rings": []}, "capacity": {"minPeople": 1, "maxPeople": 60, "seatsPerDay": null}, "guide": {"provided": false, "type": null, "languages": [], "otherLanguage": null, "included": null, "price": null}, "dropoff": {"mode": "none", "place": null, "address": null}, "privacy": "private", "itinerary": null, "schedule": {"weekdays": ["mon", "tue", "wed", "thu", "fri", "sat", "sun"], "mode": "open", "times": [], "windows": [{"from": "00:00", "to": "23:59"}], "everyMinutes": null}, "people": {"mode": "travelers", "types": [], "vehicles": []}, "perkIds": []}, {"id": "5a000000-0000-4000-8000-000000000003", "name": "In the city", "description": null, "durationMinutes": null, "startTimes": [], "included": [], "notIncluded": [], "prices": [{"peopleType": "traveler", "price": 0.0, "oldPrice": null}], "pickup": {"mode": "none", "note": null, "places": [], "center": null, "rings": []}, "capacity": {"minPeople": 1, "maxPeople": 60, "seatsPerDay": null}, "guide": {"provided": false, "type": null, "languages": [], "otherLanguage": null, "included": null, "price": null}, "dropoff": {"mode": "none", "place": null, "address": null}, "privacy": "private", "itinerary": null, "schedule": {"weekdays": ["mon", "tue", "wed", "thu", "fri", "sat", "sun"], "mode": "open", "times": [], "windows": [{"from": "00:00", "to": "23:59"}], "everyMinutes": null}, "people": {"mode": "travelers", "types": [], "vehicles": []}, "perkIds": []}, {"id": "5a000000-0000-4000-8000-000000000004", "name": "Golf transfer", "description": null, "durationMinutes": null, "startTimes": [], "included": [], "notIncluded": [], "prices": [{"peopleType": "traveler", "price": 0.0, "oldPrice": null}], "pickup": {"mode": "none", "note": null, "places": [], "center": null, "rings": []}, "capacity": {"minPeople": 1, "maxPeople": 60, "seatsPerDay": null}, "guide": {"provided": false, "type": null, "languages": [], "otherLanguage": null, "included": null, "price": null}, "dropoff": {"mode": "none", "place": null, "address": null}, "privacy": "private", "itinerary": null, "schedule": {"weekdays": ["mon", "tue", "wed", "thu", "fri", "sat", "sun"], "mode": "open", "times": [], "windows": [{"from": "00:00", "to": "23:59"}], "everyMinutes": null}, "people": {"mode": "travelers", "types": [], "vehicles": []}, "perkIds": []}]'::jsonb, NULL,
        '{"available":false,"note":null}', 1, 60, NULL, 0.00, NULL,
        '{"depositType":"none","depositValue":null,"allowFullPayment":true}', '[]', TRUE, now(), now(),
        CASE WHEN EXISTS (SELECT 1 FROM products WHERE slug = 'transfer') THEN 'transfer-system' ELSE 'transfer' END,
        'transfer');

-- 4. Bookings: the transfer details of a leg (null for other bookings).
ALTER TABLE bookings ADD COLUMN transfer JSONB;

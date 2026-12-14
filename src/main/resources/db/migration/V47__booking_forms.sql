-- Forms module (batch 5, section 5): the booking form types. Keys are fixed (categories point to them
-- by booking_form_key); the owner edits the name, the short description and the on/off switch.
CREATE TABLE booking_forms (
    key          VARCHAR(60)  PRIMARY KEY,
    name         VARCHAR(40)  NOT NULL,
    description  VARCHAR(160) NOT NULL DEFAULT '',
    active       BOOLEAN      NOT NULL DEFAULT TRUE,
    position     INTEGER      NOT NULL,
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_by   UUID         REFERENCES users (id) ON DELETE SET NULL
);

INSERT INTO booking_forms (key, name, description, position) VALUES
    ('transfer', 'Transfer form', 'From A to B: pickup, drop-off, flight number.', 1),
    ('circuit', 'Circuit form', 'Several days: start date, number of days, hotels.', 2),
    ('day-trip', 'Day trip form', 'One day: date, pickup place, number of people.', 3);

-- Batch 5 (owner, 2026-12-13).
-- Labels: a named colour or a custom hex colour "#rrggbb" (lower case). Existing colours stay.
ALTER TABLE labels DROP CONSTRAINT labels_colour_ck;
ALTER TABLE labels ADD CONSTRAINT labels_colour_ck CHECK (colour IN ('gray', 'red', 'orange', 'amber', 'green',
    'teal', 'blue', 'violet', 'pink') OR colour ~ '^#[0-9a-f]{6}$');

-- Destinations: coloured place tags on products, many-to-many, managed like labels.
CREATE TABLE destinations (
    id          UUID         PRIMARY KEY,
    name        VARCHAR(60)  NOT NULL,
    colour      VARCHAR(10)  NOT NULL DEFAULT 'gray',
    active      BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at  TIMESTAMPTZ  NOT NULL,
    updated_at  TIMESTAMPTZ  NOT NULL,
    updated_by  UUID         REFERENCES users (id) ON DELETE SET NULL,
    CONSTRAINT destinations_colour_ck CHECK (colour IN ('gray', 'red', 'orange', 'amber', 'green', 'teal', 'blue',
                                                        'violet', 'pink') OR colour ~ '^#[0-9a-f]{6}$')
);

CREATE UNIQUE INDEX destinations_name_uk ON destinations (lower(name));

-- Deleting a product or a destination removes its links.
CREATE TABLE product_destinations (
    product_id     UUID NOT NULL REFERENCES products (id) ON DELETE CASCADE,
    destination_id UUID NOT NULL REFERENCES destinations (id) ON DELETE CASCADE,
    CONSTRAINT product_destinations_pk PRIMARY KEY (product_id, destination_id)
);

CREATE INDEX product_destinations_destination_ix ON product_destinations (destination_id);

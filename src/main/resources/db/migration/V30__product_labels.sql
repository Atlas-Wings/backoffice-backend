-- Renumbered V28 -> V30 when parked (FAQ took V28, the slug V29).
-- Product labels (owner, 2026-12-11): small coloured tags ("Best seller", "New"). Many-to-many with products.
CREATE TABLE labels (
    id          UUID         PRIMARY KEY,
    name        VARCHAR(40)  NOT NULL,
    colour      VARCHAR(10)  NOT NULL DEFAULT 'gray',
    active      BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at  TIMESTAMPTZ  NOT NULL,
    updated_at  TIMESTAMPTZ  NOT NULL,
    updated_by  UUID         REFERENCES users (id) ON DELETE SET NULL,
    CONSTRAINT labels_colour_ck CHECK (colour IN ('gray', 'red', 'orange', 'amber', 'green', 'teal', 'blue',
                                                  'violet', 'pink'))
);

CREATE UNIQUE INDEX labels_name_uk ON labels (lower(name));

-- Deleting a product or a label removes its links.
CREATE TABLE product_labels (
    product_id UUID NOT NULL REFERENCES products (id) ON DELETE CASCADE,
    label_id   UUID NOT NULL REFERENCES labels (id) ON DELETE CASCADE,
    CONSTRAINT product_labels_pk PRIMARY KEY (product_id, label_id)
);

CREATE INDEX product_labels_label_ix ON product_labels (label_id);

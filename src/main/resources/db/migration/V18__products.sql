-- Module 3, Products (PRD-01..37), model v2 (owner, 2026-12-07): vehicle classes (a list, not linked to
-- prices for now), products and their images. Everything read and written with the product (options and
-- their prices, people types, lists, payment, extras) is JSONB on the product row. Money: EUR.

-- Action log: product changes get their own category.
ALTER TABLE audit_log DROP CONSTRAINT audit_log_category_ck;
ALTER TABLE audit_log ADD CONSTRAINT audit_log_category_ck
    CHECK (category IN ('ACCESS', 'USERS', 'OPERATIONS', 'CONFIG', 'PRODUCTS'));

-- PRD-21: the vehicle classes (Comfort, Luxury...). Never deleted, only turned off. Not linked to products yet.
CREATE TABLE vehicle_classes (
    id            UUID         PRIMARY KEY,
    name          VARCHAR(60)  NOT NULL,
    description   VARCHAR(200),
    display_order INTEGER      NOT NULL,
    active        BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at    TIMESTAMPTZ  NOT NULL,
    updated_at    TIMESTAMPTZ  NOT NULL,
    updated_by    UUID         REFERENCES users (id) ON DELETE SET NULL
);

CREATE UNIQUE INDEX vehicle_classes_name_uk ON vehicle_classes (lower(name));

INSERT INTO vehicle_classes (id, name, description, display_order, active, created_at, updated_at)
VALUES (gen_random_uuid(), 'Comfort', NULL, 1, TRUE, now(), now()),
       (gen_random_uuid(), 'Luxury', NULL, 2, TRUE, now(), now());

CREATE TABLE products (
    id                      UUID          PRIMARY KEY,
    name                    VARCHAR(120)  NOT NULL,
    -- PRD-04: one category, any level of the tree. A category with products can't be deleted.
    category_id             UUID          NOT NULL REFERENCES categories (id),
    overview                VARCHAR(160),
    description             TEXT,
    highlights              JSONB         NOT NULL DEFAULT '[]',
    included                JSONB         NOT NULL DEFAULT '[]',
    not_included            JSONB         NOT NULL DEFAULT '[]',
    -- {whatToBring, notAllowed, accessibility, additionalInfo}: four lists of short texts
    need_to_know            JSONB         NOT NULL,
    -- Codes from the server list (ProductCatalog), the ones that are ON
    trust_signals           JSONB         NOT NULL DEFAULT '[]',
    -- Every known people type: [{code, enabled, minAge, maxAge, minCount, maxCount}]
    people_types            JSONB         NOT NULL,
    -- [{id, name, description, durationMinutes, startTimes, included, notIncluded,
    --   prices: [{peopleType, price, oldPrice}]}], at least one. EUR. The duration is per option only.
    options                 JSONB         NOT NULL,
    -- NULL = no free cancellation; else 24, 48 or 72 hours before the start
    free_cancellation_hours INTEGER,
    -- {available, note}
    pickup                  JSONB         NOT NULL,
    -- People per booking (all types together) and seats per day (PRD-14, 15, 17)
    min_people              INTEGER       NOT NULL,
    max_people              INTEGER       NOT NULL,
    seats_per_day           INTEGER       NOT NULL,
    -- The lowest adult price of all options (or of any type if adult is off), for the list. EUR.
    price_from              NUMERIC(12, 2),
    -- The old price of that same option and people type (NULL = no discount)
    price_from_old_price    NUMERIC(12, 2),
    -- {depositType, depositValue, allowFullPayment}
    payment                 JSONB         NOT NULL,
    -- [{id, name, type, pricing, price, peopleTypePrices: [{peopleType, price}]}]
    extras                  JSONB         NOT NULL DEFAULT '[]',
    active                  BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at              TIMESTAMPTZ   NOT NULL,
    updated_at              TIMESTAMPTZ   NOT NULL,
    updated_by              UUID          REFERENCES users (id) ON DELETE SET NULL,
    CONSTRAINT products_people_ck CHECK (min_people >= 1 AND max_people >= min_people),
    CONSTRAINT products_seats_ck CHECK (seats_per_day >= 1),
    CONSTRAINT products_cancellation_ck CHECK (free_cancellation_hours IN (24, 48, 72))
);

CREATE INDEX products_category_idx ON products (category_id);

-- PRD-06: the images. The bytes are in the image storage (a local folder now, R2 later); position 1 = main.
CREATE TABLE product_images (
    id           UUID          PRIMARY KEY,
    product_id   UUID          NOT NULL REFERENCES products (id) ON DELETE CASCADE,
    position     INTEGER       NOT NULL,
    content_type VARCHAR(20)   NOT NULL,
    size_bytes   INTEGER       NOT NULL,
    storage_key  VARCHAR(200)  NOT NULL,
    created_at   TIMESTAMPTZ   NOT NULL
);

CREATE INDEX product_images_product_idx ON product_images (product_id, position);

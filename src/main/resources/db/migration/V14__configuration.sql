-- Module 2, Configuration (CFG-01..23): categories, brands (+ logo), channels, form settings.
-- updated_by keeps who changed a row last ("Changed · by Owner"); the full history is in the action log.

CREATE TABLE categories (
    id               UUID         PRIMARY KEY,
    name             VARCHAR(60)  NOT NULL,
    description      VARCHAR(200),
    display_order    INTEGER      NOT NULL,
    active           BOOLEAN      NOT NULL DEFAULT TRUE,
    -- Which booking form the category uses (CFG-07, free text until the owner confirms the list).
    booking_form_key VARCHAR(60),
    created_at       TIMESTAMPTZ  NOT NULL,
    updated_at       TIMESTAMPTZ  NOT NULL,
    updated_by       UUID         REFERENCES users (id) ON DELETE SET NULL
);

CREATE UNIQUE INDEX categories_name_uk ON categories (lower(name));

CREATE TABLE brands (
    id          UUID         PRIMARY KEY,
    -- "brand_" + 8 random letters/digits. Made by the server, never changes (CFG-09). Not secret.
    public_id   VARCHAR(20)  NOT NULL,
    name        VARCHAR(60)  NOT NULL,
    -- Normalised: https://host (lowercase, no path, no trailing slash).
    website_url VARCHAR(255) NOT NULL,
    active      BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at  TIMESTAMPTZ  NOT NULL,
    updated_at  TIMESTAMPTZ  NOT NULL,
    updated_by  UUID         REFERENCES users (id) ON DELETE SET NULL,
    CONSTRAINT brands_public_id_uk UNIQUE (public_id),
    CONSTRAINT brands_website_uk UNIQUE (website_url)
);

CREATE UNIQUE INDEX brands_name_uk ON brands (lower(name));

-- The logo is kept in the database (small: 512 KB at most), so backups and restores include it.
CREATE TABLE brand_logos (
    brand_id     UUID         PRIMARY KEY REFERENCES brands (id) ON DELETE CASCADE,
    content_type VARCHAR(40)  NOT NULL,
    bytes        BYTEA        NOT NULL,
    updated_at   TIMESTAMPTZ  NOT NULL
);

CREATE TABLE channels (
    id         UUID         PRIMARY KEY,
    name       VARCHAR(60)  NOT NULL,
    -- Lowercase a-z, 0-9 and -, used in tracking links.
    code       VARCHAR(24)  NOT NULL,
    active     BOOLEAN      NOT NULL DEFAULT TRUE,
    -- Direct and SEO: made here, can't be edited, deactivated or deleted.
    built_in   BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ  NOT NULL,
    updated_at TIMESTAMPTZ  NOT NULL,
    updated_by UUID         REFERENCES users (id) ON DELETE SET NULL,
    CONSTRAINT channels_code_uk UNIQUE (code),
    CONSTRAINT channels_code_ck CHECK (code ~ '^[a-z0-9-]{1,24}$')
);

CREATE UNIQUE INDEX channels_name_uk ON channels (lower(name));

INSERT INTO channels (id, name, code, active, built_in, created_at, updated_at)
VALUES (gen_random_uuid(), 'Direct', 'direct', TRUE, TRUE, now(), now()),
       (gen_random_uuid(), 'SEO', 'seo', TRUE, TRUE, now(), now());

-- One row: the settings of every booking form (CFG-20). JSON with a version, so keys can be added.
CREATE TABLE form_settings (
    id         SMALLINT     PRIMARY KEY,
    settings   JSONB        NOT NULL,
    updated_at TIMESTAMPTZ  NOT NULL,
    updated_by UUID         REFERENCES users (id) ON DELETE SET NULL,
    CONSTRAINT form_settings_one_row_ck CHECK (id = 1)
);

INSERT INTO form_settings (id, settings, updated_at)
VALUES (1, '{"version": 1, "whatsappNote": {"enabled": true, "text": "We may contact you on WhatsApp at this number."}}',
        now());

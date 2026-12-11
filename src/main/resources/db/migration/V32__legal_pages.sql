-- Legal pages (design/legal-pages): Privacy policy, Terms... for all brands (brand_id NULL) or one brand.
-- Save = live; active = shown on the websites. content = the editor's Tiptap JSON, cleaned by the
-- server (allow-list); html = made by the server from it. Never client HTML.
CREATE TABLE legal_pages (
    id          UUID          PRIMARY KEY,
    title       VARCHAR(120)  NOT NULL,
    -- a-z, 0-9 and single hyphens, 1 to 80 characters.
    slug        VARCHAR(80)   NOT NULL,
    brand_id    UUID          REFERENCES brands (id),
    active      BOOLEAN       NOT NULL DEFAULT TRUE,
    content     JSONB         NOT NULL,
    html        TEXT          NOT NULL,
    created_at  TIMESTAMPTZ   NOT NULL,
    created_by  UUID          REFERENCES users (id) ON DELETE SET NULL,
    updated_at  TIMESTAMPTZ   NOT NULL,
    updated_by  UUID          REFERENCES users (id) ON DELETE SET NULL,
    CONSTRAINT legal_pages_slug_ck CHECK (slug ~ '^[a-z0-9]+(-[a-z0-9]+)*$' AND length(slug) <= 80),
    -- The same slug once for All brands (NULL) and once per brand.
    CONSTRAINT legal_pages_slug_brand_uk UNIQUE NULLS NOT DISTINCT (slug, brand_id)
);

CREATE INDEX legal_pages_brand_ix ON legal_pages (brand_id);

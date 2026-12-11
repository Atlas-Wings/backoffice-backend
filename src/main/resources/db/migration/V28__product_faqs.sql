-- Product FAQ (owner, 2026-12-11): an ordered list of questions and answers per product (at most 20,
-- checked by the app). The whole list is replaced on each product save that sends it.
CREATE TABLE product_faqs (
    id          UUID           PRIMARY KEY,
    product_id  UUID           NOT NULL REFERENCES products (id) ON DELETE CASCADE,
    position    INTEGER        NOT NULL,
    question    VARCHAR(200)   NOT NULL,
    answer      VARCHAR(2000)  NOT NULL,
    created_at  TIMESTAMPTZ    NOT NULL,
    updated_at  TIMESTAMPTZ    NOT NULL,
    CONSTRAINT product_faqs_position_uk UNIQUE (product_id, position)
);

-- Sub-categories (owner decision): a tree with unlimited levels on the same table (parent_id).
-- Cycles are refused by the server. Existing categories become top-level ones (parent_id null);
-- nothing else changes.
ALTER TABLE categories ADD COLUMN parent_id UUID REFERENCES categories (id);
ALTER TABLE categories ADD CONSTRAINT categories_not_own_parent_ck CHECK (parent_id IS NULL OR parent_id <> id);

-- Names are unique inside one parent (and among the top-level ones), not across all categories.
DROP INDEX categories_name_uk;
CREATE UNIQUE INDEX categories_name_uk
    ON categories (COALESCE(parent_id, '00000000-0000-0000-0000-000000000000'::uuid), lower(name));

CREATE INDEX categories_parent_idx ON categories (parent_id);

-- Product additional information (design/option-schedule-people-info): {content: Tiptap JSON (reduced allow-list),
-- html: made by the server}, or NULL when there is none.
ALTER TABLE products ADD COLUMN additional_info JSONB;

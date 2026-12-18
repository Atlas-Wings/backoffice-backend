-- Batch 12: a calendar rule for one option of a product (scope OPTION: scope_id = the product, option_id = the
-- option). Only that option's days and prices change.
ALTER TABLE calendar_rules ADD COLUMN option_id UUID;
ALTER TABLE calendar_rules DROP CONSTRAINT calendar_rules_scope_ck;
ALTER TABLE calendar_rules ADD CONSTRAINT calendar_rules_scope_ck
    CHECK (scope IN ('ALL', 'CATEGORY', 'BRAND', 'PRODUCT', 'OPTION'));
ALTER TABLE calendar_rules ADD CONSTRAINT calendar_rules_option_ck CHECK ((scope = 'OPTION') = (option_id IS NOT NULL));

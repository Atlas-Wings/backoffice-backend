-- Module 5: a price rule can also lower prices (promos, owner). The value is signed: more than 0 = raise,
-- less than 0 = lower. Percent: -100 to 1000 (a price never goes below 0). Amount: any value but 0; the
-- changed price is cut at 0 EUR, like the product calendar.
ALTER TABLE calendar_rules DROP CONSTRAINT calendar_rules_price_ck;
ALTER TABLE calendar_rules ADD CONSTRAINT calendar_rules_price_ck CHECK (
    (kind = 'STOP' AND price_change_type IS NULL AND price_change_value IS NULL)
    OR (kind = 'RAISE' AND price_change_type = 'percent' AND price_change_value <> 0
        AND price_change_value BETWEEN -100 AND 1000)
    OR (kind = 'RAISE' AND price_change_type = 'amount' AND price_change_value <> 0));

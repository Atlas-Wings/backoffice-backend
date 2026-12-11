-- Capacity per option (design/option-capacity-guide-dropoff): a day override (price, active, seats limit)
-- is now for one option of a product. Every existing override is copied to every option of its product.
-- The old unique key (product_id, day) goes first: the copies share product and day.
ALTER TABLE product_day_overrides DROP CONSTRAINT product_day_overrides_day_uq;
ALTER TABLE product_day_overrides ADD COLUMN option_id UUID;

INSERT INTO product_day_overrides (id, product_id, option_id, day, active, seats_limit, price_change_type,
                                   price_change_value, created_at, created_by, updated_at, updated_by)
SELECT gen_random_uuid(), d.product_id, (o ->> 'id')::uuid, d.day, d.active, d.seats_limit, d.price_change_type,
       d.price_change_value, d.created_at, d.created_by, d.updated_at, d.updated_by
FROM product_day_overrides d
JOIN products p ON p.id = d.product_id
CROSS JOIN jsonb_array_elements(p.options) o
WHERE d.option_id IS NULL AND o ->> 'id' IS NOT NULL;

DELETE FROM product_day_overrides WHERE option_id IS NULL;

ALTER TABLE product_day_overrides ALTER COLUMN option_id SET NOT NULL;
ALTER TABLE product_day_overrides ADD CONSTRAINT product_day_overrides_day_uq UNIQUE (product_id, option_id, day);

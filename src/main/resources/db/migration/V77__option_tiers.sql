-- Design t6e (owner, 2026-12-24): each product option may have a tier, kept in products.options[*].tier. Null or
-- absent = no tier. Options of one product may share a tier. The app checks it on save; this guards the stored JSON.
ALTER TABLE products ADD CONSTRAINT products_option_tier_check CHECK (
    NOT jsonb_path_exists(options,
        '$[*] ? (exists(@.tier) && @.tier != null && !(@.tier == "STARTER" || @.tier == "CLASSIC" || @.tier == "MOST_POPULAR" || @.tier == "PREMIUM" || @.tier == "ULTIMATE"))'));

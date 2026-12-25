-- Transfer zones and the GOLF kind (design/transfer-product/zones-contract.md, owner 2026-12-25). The zones live in
-- the transfer JSON; only the kind gets a database check.
ALTER TABLE products ADD CONSTRAINT products_transfer_kind_check
    CHECK (type <> 'TRANSFER' OR transfer ->> 'kind' IN ('AIRPORT', 'CITY_TO_CITY', 'IN_CITY', 'GOLF'));

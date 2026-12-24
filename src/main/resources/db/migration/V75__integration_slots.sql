-- Settings › Integrations v2 (owner, 2026-12-24, design/batch-24/integrations-v2-contract.md): every service but
-- Google Maps has one Test slot and one Live slot (one value per kind each), and a Test | Live switch picks the slot
-- the app uses. Google Maps keeps its list of named keys (one on per kind), slot NULL.
ALTER TABLE integration_keys ADD COLUMN slot VARCHAR(4);

-- The switch: the active slot of each service (no row = the service's default, see IntegrationCatalog).
CREATE TABLE integration_modes (
    service      VARCHAR(20)  PRIMARY KEY,
    active_slot  VARCHAR(4)   NOT NULL CHECK (active_slot IN ('test', 'live')),
    updated_at   TIMESTAMPTZ  NOT NULL,
    updated_by   UUID         REFERENCES users (id) ON DELETE SET NULL
);

-- The one-time import of the server's env keys, per service (done = never again).
CREATE TABLE integration_env_imports (
    service      VARCHAR(20)  PRIMARY KEY,
    imported_at  TIMESTAMPTZ  NOT NULL
);

-- 1. A key that is on goes to the slot of its mode: Stripe secret/publishable by prefix (sk_test_ → test), the
--    Stripe webhook secret with the active secret key (else the active publishable key, else test), every other
--    service to live.
UPDATE integration_keys k SET slot = CASE
        WHEN k.service = 'stripe' AND k.kind IN ('secret_key', 'publishable_key') THEN coalesce(k.mode, 'test')
        WHEN k.service = 'stripe' THEN coalesce(
            (SELECT s.mode FROM integration_keys s WHERE s.service = 'stripe' AND s.kind = 'secret_key' AND s.active),
            (SELECT s.mode FROM integration_keys s WHERE s.service = 'stripe' AND s.kind = 'publishable_key' AND s.active),
            'test')
        ELSE 'live' END
WHERE k.service <> 'maps' AND k.active;

-- 2. The switch (from the keys that are on): Stripe = the mode of its secret key, else of its publishable key; the
--    other services = live.
INSERT INTO integration_modes (service, active_slot, updated_at)
SELECT 'stripe', coalesce(
           (SELECT mode FROM integration_keys WHERE service = 'stripe' AND kind = 'secret_key' AND active),
           (SELECT mode FROM integration_keys WHERE service = 'stripe' AND kind = 'publishable_key' AND active),
           'test'), now()
WHERE EXISTS (SELECT 1 FROM integration_keys WHERE service = 'stripe');
INSERT INTO integration_modes (service, active_slot, updated_at)
SELECT DISTINCT service, 'live', now() FROM integration_keys WHERE service IN ('resend', 'turnstile', 'whatsapp');

-- 3. A Stripe secret/publishable key that is off goes to the slot of its mode when that slot is still free (the most
--    recently changed one first).
UPDATE integration_keys k SET slot = k.mode
WHERE k.id IN (
    SELECT DISTINCT ON (x.kind, x.mode) x.id FROM integration_keys x
    WHERE x.service = 'stripe' AND x.kind IN ('secret_key', 'publishable_key') AND NOT x.active AND x.mode IS NOT NULL
      AND NOT EXISTS (SELECT 1 FROM integration_keys y
                      WHERE y.service = 'stripe' AND y.kind = x.kind AND y.slot = x.mode)
    ORDER BY x.kind, x.mode, x.updated_at DESC);

-- 4. The other keys that were off have no slot: removed (Maps keeps all its keys).
DELETE FROM integration_keys WHERE service <> 'maps' AND slot IS NULL;

-- 5. Slots use the slot, not "active"; their name is the slot's (via a unique name first: no clash on the way).
UPDATE integration_keys SET active = false, name = 'slot ' || id::text WHERE slot IS NOT NULL;
UPDATE integration_keys SET name = CASE slot WHEN 'test' THEN 'Test' ELSE 'Live' END WHERE slot IS NOT NULL;

CREATE UNIQUE INDEX integration_keys_slot_ux ON integration_keys (service, kind, slot) WHERE slot IS NOT NULL;
ALTER TABLE integration_keys ADD CONSTRAINT integration_keys_slot_ck CHECK (slot IS NULL OR slot IN ('test', 'live'));

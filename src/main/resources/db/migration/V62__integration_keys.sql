-- Settings › Integrations (owner, 2026-12-22, design/batch-15/integrations-contract.md): API keys kept in the back
-- office, owner only. Several keys per kind, exactly one active per kind (unique index below). The value is
-- encrypted (AES-256-GCM, base64(IV + ciphertext + tag)); only its last 4 characters are kept in clear.
CREATE TABLE integration_keys (
    id           UUID         PRIMARY KEY,
    service      VARCHAR(20)  NOT NULL,
    kind         VARCHAR(40)  NOT NULL,
    name         VARCHAR(80)  NOT NULL,
    value_enc    TEXT         NOT NULL,
    last4        VARCHAR(4)   NOT NULL,
    -- Stripe secret and publishable keys: test or live (from the prefix); else null.
    mode         VARCHAR(4),
    active       BOOLEAN      NOT NULL DEFAULT false,
    created_at   TIMESTAMPTZ  NOT NULL,
    updated_at   TIMESTAMPTZ  NOT NULL,
    updated_by   UUID         REFERENCES users (id) ON DELETE SET NULL,
    test_at      TIMESTAMPTZ,
    test_ok      BOOLEAN,
    test_message VARCHAR(300)
);
CREATE UNIQUE INDEX integration_keys_one_active_ux ON integration_keys (service, kind) WHERE active;
CREATE UNIQUE INDEX integration_keys_name_ux ON integration_keys (service, kind, lower(name));
CREATE INDEX integration_keys_service_ix ON integration_keys (service, name);

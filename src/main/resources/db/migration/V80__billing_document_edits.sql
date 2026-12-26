-- Billing documents can be edited after issue (owner, 2026-12-26, design/billing-edit/contract.md). The original
-- billing_documents row stays as it is (its trigger still refuses changes): an edit writes the document's current
-- version here, and every change is kept in billing_document_changes (append-only).
CREATE TABLE billing_document_current (
    document_id  UUID         PRIMARY KEY REFERENCES billing_documents (id) ON DELETE CASCADE,
    type         VARCHAR(10)  NOT NULL,
    number       VARCHAR(20)  NOT NULL,
    version      INTEGER      NOT NULL,
    data         JSONB        NOT NULL,
    updated_at   TIMESTAMPTZ  NOT NULL,
    updated_by   UUID,
    CONSTRAINT billing_document_current_number UNIQUE (type, number)
);

CREATE TABLE billing_document_changes (
    id           BIGSERIAL    PRIMARY KEY,
    document_id  UUID         NOT NULL REFERENCES billing_documents (id) ON DELETE CASCADE,
    version      INTEGER      NOT NULL,
    changed_at   TIMESTAMPTZ  NOT NULL,
    changed_by   UUID,
    changes      JSONB        NOT NULL,
    CONSTRAINT billing_document_changes_version UNIQUE (document_id, version)
);
CREATE INDEX billing_document_changes_document_idx ON billing_document_changes (document_id);

-- The history is never changed or deleted (a test database may delete with billing.allow_delete, as for documents).
CREATE TRIGGER billing_document_changes_no_change BEFORE UPDATE OR DELETE ON billing_document_changes
    FOR EACH ROW EXECUTE FUNCTION billing_documents_immutable();

-- The daily EUR rates (one row per day and pair), from a free outside source; the last one is kept when a fetch fails.
CREATE TABLE exchange_rates (
    base        VARCHAR(3)     NOT NULL,
    quote       VARCHAR(3)     NOT NULL,
    rate_date   DATE           NOT NULL,
    rate        NUMERIC(18, 8) NOT NULL,
    source      VARCHAR(60)    NOT NULL,
    fetched_at  TIMESTAMPTZ    NOT NULL,
    PRIMARY KEY (base, quote, rate_date)
);

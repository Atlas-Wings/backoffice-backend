-- Batch 22 (owner, 2026-12-23, design/batch-22/email-templates-contract.md): the owner's versions of the emails,
-- workspace-wide. No row = the built-in email. key = one of EmailTemplateCatalog's keys.
CREATE TABLE email_templates (
    key         VARCHAR(40)   PRIMARY KEY,
    subject     VARCHAR(200)  NOT NULL,
    html        TEXT          NOT NULL,
    updated_at  TIMESTAMPTZ   NOT NULL,
    updated_by  UUID          REFERENCES users (id) ON DELETE SET NULL
);

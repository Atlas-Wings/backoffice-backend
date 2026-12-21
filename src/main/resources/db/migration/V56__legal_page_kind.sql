-- Legal page type (owner, 2026-12-21): chosen from a fixed list. Existing pages: from the slug when it clearly
-- matches (checked in this order), else OTHER.
ALTER TABLE legal_pages ADD COLUMN kind VARCHAR(30) NOT NULL DEFAULT 'OTHER';
ALTER TABLE legal_pages ADD CONSTRAINT legal_pages_kind_ck
    CHECK (kind IN ('TERMS', 'PRIVACY', 'CANCELLATION', 'REFUND', 'COOKIES', 'LEGAL_NOTICE', 'OTHER'));

UPDATE legal_pages
SET kind = CASE
    WHEN slug ~ '(legal-notice|mentions)' THEN 'LEGAL_NOTICE'
    WHEN slug ~ 'cookie' THEN 'COOKIES'
    WHEN slug ~ 'privacy' THEN 'PRIVACY'
    WHEN slug ~ 'cancel' THEN 'CANCELLATION'
    WHEN slug ~ 'refund' THEN 'REFUND'
    WHEN slug ~ '(terms|conditions)' THEN 'TERMS'
    ELSE 'OTHER' END;

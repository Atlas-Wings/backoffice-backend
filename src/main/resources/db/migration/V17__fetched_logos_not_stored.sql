-- Owner decision: a logo fetched from a brand's website is no longer stored; the server fetches
-- it live (in-memory cache only). brand_logos keeps the UPLOADED logos only.
-- A stored logo came from the website when the brand's last BRAND_LOGO_CHANGED entry in the
-- action log says "source": "website" (an upload has no source). Those rows are removed.
DELETE FROM brand_logos l
 WHERE (SELECT a.new_value ->> 'source'
          FROM audit_log a
         WHERE a.action = 'BRAND_LOGO_CHANGED'
           AND a.target_type = 'BRAND'
           AND a.target_id = l.brand_id::text
         ORDER BY a.created_at DESC, a.id DESC
         LIMIT 1) = 'website';

COMMENT ON TABLE brand_logos IS 'Uploaded brand logos only; logos from the websites are fetched live, never stored.';

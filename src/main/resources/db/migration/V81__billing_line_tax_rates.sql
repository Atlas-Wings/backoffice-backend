-- TVA per line (owner, 2026-12-26, design/billing-edit/contract.md draft 3): every line of an edited document gets
-- the document's rate and mode as its own taxRate and taxMode. tax.rate and tax.mode stay only as the defaults of a
-- new line. The history is not changed.
UPDATE billing_document_current
SET data = jsonb_set(data, '{lines}', coalesce((
        SELECT jsonb_agg(l
                         || CASE WHEN l ? 'taxRate' AND l -> 'taxRate' <> 'null'::jsonb THEN '{}'::jsonb
                                 ELSE jsonb_build_object('taxRate', coalesce(data -> 'tax' -> 'rate', '10'::jsonb)) END
                         || CASE WHEN l ? 'taxMode' AND l -> 'taxMode' <> 'null'::jsonb THEN '{}'::jsonb
                                 ELSE jsonb_build_object('taxMode', coalesce(data -> 'tax' -> 'mode', '"INCLUDED"'::jsonb)) END
                         ORDER BY ord)
        FROM jsonb_array_elements(data -> 'lines') WITH ORDINALITY AS x(l, ord)), '[]'::jsonb))
WHERE jsonb_typeof(data -> 'lines') = 'array';

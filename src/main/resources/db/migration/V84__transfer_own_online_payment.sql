-- Online payment per form (owner, 2026-12-31): the transfer form gets its OWN switch and deposit rule (transfer
-- settings rules.onlineEnabled and rules.payment). Nothing changes on the day of the release: the switch takes
-- today's shared value (form settings payment.onlineEnabled, missing = off), and a rule that is "default" or missing
-- takes today's effective rule (form settings payment.defaultRule, missing = none). Any other rule is kept.
UPDATE transfer_settings t
SET settings = jsonb_set(t.settings, '{rules}',
        coalesce(t.settings -> 'rules', '{}'::jsonb)
        || jsonb_build_object('onlineEnabled',
               coalesce((f.settings -> 'payment' ->> 'onlineEnabled')::boolean, false))
        || CASE
               WHEN jsonb_typeof(t.settings -> 'rules' -> 'payment') IS DISTINCT FROM 'object'
                    OR coalesce(t.settings -> 'rules' -> 'payment' ->> 'depositType', 'default') = 'default'
               THEN jsonb_build_object('payment',
                        CASE WHEN jsonb_typeof(f.settings -> 'payment' -> 'defaultRule') = 'object'
                             THEN f.settings -> 'payment' -> 'defaultRule'
                             ELSE '{"depositType": "none", "depositValue": null, "allowFullPayment": true}'::jsonb
                        END)
               ELSE '{}'::jsonb
           END,
        true)
FROM form_settings f
WHERE t.id = 1 AND f.id = 1;

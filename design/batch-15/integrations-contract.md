# Settings › Integrations: API keys in the back office (owner, 2026-12-22)

Design: `design/batch-14/integrations/v3/`. **Owner only**: every endpoint below gives 403 `forbidden` to any other role.

## Services and kinds (server config: a new service is one entry in `IntegrationCatalog`)

| service | kind | label | secret? | format check | test |
|---|---|---|---|---|---|
| `stripe` | `secret_key` | Secret key | yes | `sk_test_` / `sk_live_` / `rk_test_` / `rk_live_` | GET Stripe `/v1/balance` |
| `stripe` | `webhook_secret` | Webhook secret | yes | `whsec_` | format only (Stripe uses it to sign events, so it can't be tested online) |
| `stripe` | `publishable_key` | Publishable key | no | `pk_test_` / `pk_live_` | format only |
| `resend` | `api_key` | API key | yes | `re_` | GET Resend `/domains` (a "sending only" key answers `restricted_api_key`; it counts as accepted) |
| `maps` | `browser_key` | Browser key | no | `AIza` | Geocode one fixed address (a key limited to websites answers "referer restrictions"; it counts as accepted) |
| `maps` | `server_key` | Server key | yes | `AIza` | Routes API, one fixed trip (this is the key the transfer form's km use) |
| `turnstile` | `site_key` | Site key | no | not empty | format only |
| `turnstile` | `secret_key` | Secret key | yes | not empty | siteverify with a dummy token: `invalid-input-response` = the key is accepted, `invalid-input-secret` = a bad key |
| `whatsapp` | `access_token` | Access token | yes | `EAA` | Graph API `GET /{phone_number_id}?fields=display_phone_number,verified_name,quality_rating`, using the active phone number ID; shows the number, the verified name and the quality |
| `whatsapp` | `app_secret` | App secret | yes | 32 characters, a-f and digits | format only (used later to check webhook signatures) |
| `whatsapp` | `phone_number_id` | Phone number ID | no, **shown in full** | digits only | the same Graph API call, using the active access token |
| `whatsapp` | `business_account_id` | WhatsApp Business Account ID | no, **shown in full** | digits only | format only |

Every value is 8 to 500 characters, with no spaces. All values are **encrypted at rest** (AES-256-GCM, the same server key `APP_TOTP_ENCRYPTION_KEY`). A value is never logged, never written to the audit log and never returned.

## The key object (the only shape the API returns)

```json
{ "id": "uuid", "service": "stripe", "kind": "secret_key", "kindLabel": "Secret key",
  "name": "Live main", "last4": "x9Qa", "active": true, "mode": "live",
  "createdAt": "…", "updatedAt": "…", "updatedBy": { "id": "uuid", "name": "Hicham" },
  "lastTest": { "at": "…", "ok": true, "message": "Stripe accepted the key (live mode)" },
  "value": "106540352242922" }
```

- `value` is only there for ids (`showFull`: WhatsApp `phone_number_id` and `business_account_id`). It is never there for keys.

- `mode` is only set for Stripe secret and publishable keys: `test` or `live`, read from the key's prefix.
- `lastTest` is `null` before the first test.
- `message` is short, in plain English, and never contains the key.

## Endpoints

| method | path | body | answer |
|---|---|---|---|
| GET | `/api/integrations/services` | – | `[{service, label, logoUrl, kinds:[{kind, label, secret, showFull}]}]` |
| GET | `/api/integrations/services/{service}/logo` | – | the service's logo image, fetched live from its website (stripe.com, resend.com, maps.google.com, cloudflare.com, whatsapp.com) and kept in memory for 12 h, like a brand's website logo. Nothing is stored. 404 `logo_not_found` means there is no logo: show the name. |
| GET | `/api/integrations/keys?service=stripe` | – | `[key]`, sorted by name (the table searches, filters, sorts and pages in the browser) |
| POST | `/api/integrations/keys` | `{service, kind, name, value, active?, password}` | 201 key |
| PUT | `/api/integrations/keys/{id}/value` | `{value, password}` | 200 key (replace the key) |
| PATCH | `/api/integrations/keys/{id}` | `{name}` | 200 key (rename; no password needed) |
| POST | `/api/integrations/keys/{id}/activate` | `{password}` | 200 key |
| POST | `/api/integrations/keys/{id}/deactivate` | `{password}` | 200 key |
| POST | `/api/integrations/keys/{id}/remove` | `{password}` | 204 |
| POST | `/api/integrations/keys/{id}/test` | – | 200 key (with the new `lastTest`) |

- **Exactly one active key per kind.**
  - Turning one on turns the others off, in one transaction (also guarded by a unique index in the database).
  - The **first key of a kind is on** by itself; later ones are off unless `active: true` is sent.
  - "Off" for every key of a kind is allowed: the server then uses its env value (see Runtime below).
- **Test runs by itself** after an add or a replace (the answer already has `lastTest`), **and** on click (`/test`).
- **Password**: add, replace, activate, deactivate and remove need the owner's current password.
  - Wrong password: 403 `invalid_password` with `attemptsLeft`.
  - It counts like a wrong login: the 5th wrong try locks the account (423 `locked`), the same as 2FA.
- **Errors**:
  - 400 `invalid_key` with `reasons`, for example:
    - `name: 1 to 80 characters`
    - `name: already used for this kind`
    - `value: a Stripe secret key starts with sk_test_, sk_live_, rk_test_ or rk_live_`
    - `kind: one of secret_key, webhook_secret, publishable_key`
  - 404 `key_not_found`.
  - 403 `forbidden` for any role but the owner.
- **Audit log**: `INTEGRATION_KEY_ADDED`, `_REPLACED`, `_RENAMED`, `_ACTIVATED`, `_DEACTIVATED`, `_REMOVED` and `_TESTED`. Each entry holds `{service, kind, name, last4}` only.

## Runtime: what uses the keys

Each service uses the active key for its kind. When no key of that kind is on, it falls back to today's env var, so nothing breaks today. The keys are kept in memory and the cache is cleared after every change (on commit).

| what | key | env fallback |
|---|---|---|
| Stripe payments, links and webhook signatures | `stripe.secret_key`, `stripe.webhook_secret` | `STRIPE_SECRET_KEY`, `STRIPE_WEBHOOK_SECRET` |
| Booking form card fields (`/api/public/form` `publishableKey`, `mode`) | `stripe.publishable_key` | `STRIPE_PUBLISHABLE_KEY` |
| Emails | `resend.api_key` | `RESEND_API_KEY` |
| Transfer form km | `maps.server_key` | `GOOGLE_MAPS_SERVER_KEY` |
| Login bot check | `turnstile.secret_key` | `TURNSTILE_SECRET_KEY` |
| New `GET /api/public/keys` (no login): `{turnstileSiteKey, mapsBrowserKey}` | `turnstile.site_key`, `maps.browser_key` | `null` (the frontend keeps its built-in value) |

WhatsApp Business (Cloud API): the keys are stored and tested only, and nothing sends messages yet. The Graph API version is `app.integrations.graph-version` (default `v23.0`).

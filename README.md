# backoffice-backend

Backend API for the Atlas Wings back office (bookings, clients, payments).
Built with Spring Boot 4 and Java 21, with PostgreSQL 18 as the database.

Status: login and sessions are done (Module 1, part 1). 2FA, roles screens and the action log come next.

## Requirements

- Java 21
- Docker (for the local database and for tests)

You do not need to install Maven. Use the Maven wrapper (`./mvnw`, or `mvnw.cmd` on Windows).

## Run everything locally (one command, no Java needed)

Docker must be running. From this folder:

```bash
docker compose --profile app up -d --build      # start (or update after a git pull)
docker compose --profile app ps                 # status
docker compose --profile app stop               # stop (data is kept)
docker compose --profile app down -v            # reset: delete the local database too
```

- Backend: http://localhost:8080 (Swagger: http://localhost:8080/swagger-ui.html). Database: `localhost:5432`
  (db, user and password: `backoffice`). Data is kept in the Docker volume `backoffice-postgres-data`.
- The frontend (http://localhost:3000) uses this backend. Reset and invite links point to http://localhost:3000.
- Local settings: profile `dev`, cookies not Secure, Swagger on, no emails sent, a DEV ONLY 2FA key (in `compose.yaml`).
- **Local owner:** `admin@atlaswings.ma`. Its random password is written once to `./bootstrap/owner-password.txt`
  (git-ignored) at the first start. After a reset (`down -v`), delete that file before starting again, so a new owner
  and a new password are made.
- **Reset and invite links** are not emailed locally. They appear in the backend log:

  ```bash
  docker compose logs backend | grep -A10 "EMAIL (not sent"
  ```

  (Windows PowerShell: `docker compose logs backend | Select-String -Context 0,10 "EMAIL \(not sent"`)

## Run locally with Java 21

```bash
./mvnw spring-boot:run
```

This starts the Postgres container from `compose.yaml` for you and runs the app on http://localhost:8080.
You can also start the database yourself with `docker compose up -d`.

Check that it works:

```bash
curl http://localhost:8080/actuator/health
curl http://localhost:8080/api/ping
```

### First login (local)

On the first start, the app creates the OWNER `admin@atlaswings.ma` with a random password and
writes it once to `./bootstrap/owner-password.txt` (git-ignored). Log in with it, then delete the file.
The password is never printed in the logs.

Forgot password locally: with no `RESEND_API_KEY`, no email is sent; the reset link is printed in the
log (DEBUG level, `LoggingMailSender`).

## API docs (Swagger, local only)

Run the app locally, then open http://localhost:8080/swagger-ui.html (raw OpenAPI JSON: http://localhost:8080/v3/api-docs).
Swagger is on only for local runs and tests. The `prod` profile turns it off, so these pages do not exist in production.

## Run tests

```bash
./mvnw verify
```

Tests start a temporary Postgres with Testcontainers, so Docker must be running.

No Java 21 on your PC? Run the tests inside Docker instead (Docker must be running):

```bash
docker run --rm -v "$PWD":/workspace -w /workspace \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal \
  eclipse-temurin:21-jdk ./mvnw -B verify
```

## Build the Docker image

```bash
docker build -t backoffice-backend .
```

The image uses the `prod` profile, so you must pass the database variables, `APP_BASE_URL` and `RESEND_API_KEY`:

```bash
docker run -p 8080:8080 \
  -e SPRING_DATASOURCE_URL=jdbc:postgresql://host:5432/backoffice \
  -e SPRING_DATASOURCE_USERNAME=... \
  -e SPRING_DATASOURCE_PASSWORD=... \
  -e APP_BASE_URL=https://hub.atlaswings.ma \
  -e RESEND_API_KEY=... \
  -v "$PWD/bootstrap":/app/bootstrap \
  backoffice-backend
```

The image runs as a non-root user (uid 10001) and has a Docker `HEALTHCHECK` on the readiness probe.
The folder mounted at `/app/bootstrap` must be writable by uid 10001.

## Deploy

Every push to `main` runs `.github/workflows/ci-cd.yml`: build & test, then build & push the Docker image, then deploy to the VPS. See [deploy/README.md](deploy/README.md).

## Environment variables

See `.env.example`. Never commit real secrets.

| Variable | Description | Local default |
| --- | --- | --- |
| `SPRING_PROFILES_ACTIVE` | Empty for local, `prod` in production | (empty) |
| `SPRING_DATASOURCE_URL` | JDBC URL of the database | `jdbc:postgresql://localhost:5432/backoffice` |
| `SPRING_DATASOURCE_USERNAME` | Database user | `backoffice` |
| `SPRING_DATASOURCE_PASSWORD` | Database password | `backoffice` (local only) |
| `SERVER_PORT` | HTTP port | `8080` |
| `APP_TIME_ZONE` | Business time zone (JVM default; API and database stay in UTC) | `Africa/Casablanca` |
| `APP_BASE_URL` | Frontend address, used in reset links (`<APP_BASE_URL>/reset-password?token=...`) | `http://localhost:3000` |
| `RESEND_API_KEY` | Resend API key for reset emails. Empty = link logged at DEBUG (local only) | (empty) |
| `APP_MAIL_FROM` | Email sender | `Atlas Wings <no-reply@atlaswings.ma>` |
| `APP_BOOTSTRAP_OWNER_EMAIL` | First OWNER, created when there is no OWNER | `admin@atlaswings.ma` |
| `APP_BOOTSTRAP_PASSWORD_FILE` | Where its one-time password is written | `./bootstrap/owner-password.txt` (prod: `/app/bootstrap/owner-password.txt`) |
| `APP_TOTP_ENCRYPTION_KEY` | AES key for 2FA secrets, base64 of 32 bytes (`openssl rand -base64 32`). Empty = random key for this run (local only). Never change it in prod | (empty) |

In the `prod` profile the database variables, `APP_BASE_URL`, `RESEND_API_KEY` and `APP_TOTP_ENCRYPTION_KEY` have no defaults:
the app will not start if one is missing.

## Times

Rule: the API stores and sends times in UTC (ISO-8601 with `Z`, e.g. `2026-11-30T14:03:41Z`); the frontend converts them to `Africa/Casablanca` for display.

## Endpoints

Public (no login):

- `GET /api/ping` - simple check that the API answers
- `GET /actuator/health` - overall status
- `GET /actuator/health/liveness` - liveness probe
- `GET /actuator/health/readiness` - readiness probe

Auth (full details in Swagger):

| Call | Answer |
| --- | --- |
| `GET /api/auth/csrf` | 204, sets the `XSRF-TOKEN` cookie |
| `POST /api/auth/login` `{email,password}` | 200 me + `SESSION` cookie · 401 `invalid_credentials` · 423 `locked` + `retryAfterSeconds` |
| `POST /api/auth/logout` | 204 |
| `POST /api/auth/logout-all` | 204 (every session of the user) · 401 |
| `GET /api/auth/me` (also `GET /api/me`) | 200 me · 401 `unauthorized` |
| `POST /api/auth/forgot-password` `{email}` | 202 always |
| `POST /api/auth/reset-password` `{token,newPassword}` | 204 · 400 `invalid_or_expired_token` · 422 `weak_password` + `reasons` |
| `GET /api/auth/invitation?token=` | 200 `{email,displayName,role,fleetType}` · 400 `invalid_or_expired_token` |
| `POST /api/auth/accept-invite` `{token,password}` | 200 me + `SESSION` cookie (logged in) · 400 `invalid_or_expired_token` · 422 `weak_password` |

"me" = `{id,email,displayName,role,fleetType,twoFactorRequired,twoFactorEnabled}` (`fleetType` is null unless FLEET).

Login and accept-invite answer "me" when the login is done, or `{"status":"2fa_required"}` / `{"status":"2fa_setup_required"}`
when the 2FA step is missing (see below).

Errors are JSON: `{"error":"code","message":"..."}`.

- **CSRF:** call `GET /api/auth/csrf` once. Then send the value of the `XSRF-TOKEN` cookie in the
  `X-XSRF-TOKEN` header on every POST (login too). Login and logout send a new `XSRF-TOKEN` cookie:
  always read the current cookie value.
- **Session:** `SESSION` cookie (HttpOnly, SameSite=Lax, path `/`, Secure in prod). Ends after 12 hours
  without a request, and 12 hours after login in any case.
- **Lock:** 5 wrong passwords in a row lock the account for 15 minutes. The 5th wrong one already answers 423.
- **Password rules:** 10 to 128 characters, not a common password (`common-passwords.txt`), not the email.
  `reasons`: `too_short`, `too_long`, `too_common`, `same_as_email`.
- **Reset link:** works once, expires after 1 hour. A reset logs the user out of every session.

Two-factor (authenticator app, TOTP 6 digits, 30 s, issuer "Atlas Wings"):

| Call | Who | Answer |
| --- | --- | --- |
| `POST /api/auth/2fa/verify` `{code}` or `{backupCode}` | half-done login (`2fa_required`) | 200 me (login done) · 401 `invalid_code` · 423 `locked` |
| `POST /api/auth/2fa/setup` | half-done login (`2fa_setup_required`) or logged in | 200 `{secret,otpauthUri,qrCode}` (QR = SVG data URL) · 409 `already_enabled` |
| `POST /api/auth/2fa/confirm` `{code}` | same as setup | 200 `{backupCodes:[10],user}` (codes shown ONCE; `user` = me when it finished a login) · 401 `invalid_code` |
| `POST /api/auth/2fa/backup-codes` `{code}` | logged in | 200 `{backupCodes:[10]}` (old ones die) |
| `POST /api/auth/2fa/disable` `{code}` | logged in | 204 · 409 `two_factor_required` |
| `PUT /api/users/{id}/two-factor` `{required}` | OWNER only | 200 user |
| `POST /api/users/{id}/two-factor/reset` | OWNER only, not on the OWNER | 200 user (their sessions end) |

- A half-done login can only call the 2FA endpoints (other calls: 403 `two_factor_pending`) and ends after 10 minutes.
- Wrong codes count toward the same lock as wrong passwords (5 in a row = 15 minutes).
- A code works once (no replay); one 30 s step of clock drift is accepted.
- Secrets are encrypted at rest (AES-GCM, `APP_TOTP_ENCRYPTION_KEY`). 10 backup codes, hashed, single use.

Users (OWNER and MANAGER only; a MANAGER only sees and manages FLEET users, others answer 404):

| Call | Answer |
| --- | --- |
| `GET /api/users?role=&status=&q=&page=0&size=20` | 200 `{items,page,size,totalItems,totalPages}` (status: `INVITED`, `ACTIVE`, `DISABLED`) |
| `GET /api/users/{id}` | 200 user · 404 `user_not_found` |
| `POST /api/users/invitations` `{email,displayName,role,fleetType?}` | 201 user · 400 `invalid_fleet_type` · 403 `forbidden` · 409 `email_taken` |
| `POST /api/users/{id}/invitation/resend` | 204 (old link dies) · 409 `not_pending` |
| `DELETE /api/users/{id}/invitation` | 204 (pending user removed) · 409 `not_pending` |
| `POST /api/users/{id}/disable` | 200 user (all their sessions end) · 403 `forbidden` |
| `POST /api/users/{id}/enable` | 200 user |
| `PUT /api/users/{id}/role` `{role,fleetType?}` | 200 user (their sessions end) · 403 `forbidden` · OWNER only |

user = `{id,email,displayName,role,fleetType,status,enabled,invitedBy:{id,displayName},invitedAt,activatedAt,lastLoginAt,createdAt,twoFactorRequired,twoFactorEnabled}`.

- **Roles:** OWNER, MANAGER, FLEET (FLEET has `fleetType` DRIVER or CAR). No public sign-up.
- **Invites:** OWNER invites MANAGER or FLEET; MANAGER invites FLEET; nobody invites OWNER. The email link
  `<APP_BASE_URL>/accept-invite?token=...` works once, for 7 days.
- **Disable, never delete.** The OWNER can never be disabled or demoted; nobody becomes OWNER.
- **FLEET** only reaches `/api/auth/*`, `/api/me` and `/api/fleet/trips` (empty list for now). Everything else: 403.

Action log (ACC-17..22):

| Call | Who | Answer |
| --- | --- | --- |
| `GET /api/audit?userId=&action=&category=&from=&to=&targetType=&targetId=&page=0&size=50` | OWNER: all. MANAGER: category `OPERATIONS` only. FLEET: 403 | 200 `{items,page,size,totalItems,totalPages}`, newest first |

entry = `{id,at,actor:{type,id,email,displayName},action,category,targetType,targetId,oldValue,newValue,clientIp,peerIp,userAgent}`.
`from` (inclusive) and `to` (exclusive) are ISO-8601 instants. `userId` matches the actor or the target user.

- **One append-only table** `audit_log`. A database trigger refuses UPDATE, DELETE and TRUNCATE; there is no API to change it.
- **Categories:** ACCESS (logins, logouts, passwords, own 2FA), USERS (invites, roles, disable/enable, 2FA rules), CONFIG (Module 2, OWNER only) and OPERATIONS (later modules).
- **Recorded now:** LOGIN_SUCCESS, LOGIN_FAILED (`newValue.reason`: wrong_password / wrong_code), ACCOUNT_LOCKED, LOGIN_BLOCKED, LOGOUT, LOGOUT_ALL,
  PASSWORD_RESET_REQUESTED, PASSWORD_RESET, TWO_FACTOR_ENABLED, TWO_FACTOR_DISABLED, BACKUP_CODES_REGENERATED, USER_INVITED, INVITE_RESENT,
  INVITE_CANCELLED, USER_ACTIVATED, USER_DISABLED, USER_ENABLED, ROLE_CHANGED, TWO_FACTOR_REQUIRED_CHANGED, TWO_FACTOR_RESET, OWNER_CREATED (actor SYSTEM).
  Failed logins for unknown emails are not recorded (people sometimes type a password in the email field).
- **For later modules:** inject `AuditLog` and call `record(action, actorId, targetType, targetId, oldValue, newValue)` in the same
  transaction as the change. Never put passwords, tokens or secrets in the values.
- **Client IP:** `clientIp` = first `X-Forwarded-For` address, `peerIp` = the direct peer (the proxy). Until the backend is only reachable
  through Vercel and Caddy (BUGS #1), anyone calling it directly can fake `clientIp`. Caddy must pass Vercel's `X-Forwarded-For` through.

### Configuration (Module 2)

`/api/config/**` is **OWNER only** (CFG-01): MANAGER and FLEET get 403. **Nothing is ever deleted**
(owner decision): categories, brands and channels are only activated or deactivated; DELETE answers 405. Every create, edit, activate, deactivate,
delete, reorder, logo change and form settings save is in the action log, category CONFIG (CFG-02).

- **Categories** `/api/config/categories`: name 2–60 (unique, case does not matter), description ≤ 200,
  displayOrder ≥ 1, bookingFormKey (free text until CFG-07). `PUT /order` sets 1, 2, 3… Never deleted, only
  deactivated (owner decision): DELETE answers 405.
- **Brands** `/api/config/brands`: website https only, domain only, stored as `https://host`, unique. `publicId`
  (`brand_` + 8 letters/digits) is made once and never changes (CFG-09). Logo: PNG, WebP or plain SVG, 512 KB at most,
  kept in the database (`brand_logos`), served with a sandbox CSP.
  `POST /api/config/brands/logo-preview {websiteUrl}` fetches the logo from the site (apple-touch-icon, largest icon,
  og:image, /favicon.ico) and returns a preview + `token`; send it as `logoPreviewToken` when saving the brand. SSRF guard: https
  and port 443 only, every host resolved and refused if not public (also after each redirect, 3 at most), 5 s, 512 KB,
  no cookies; images checked from their bytes (PNG, JPEG, WebP, ICO, plain SVG). Known limit: DNS rebinding between the
  check and the connect is not caught.
- **Channels** `/api/config/channels`: code 1–24 of a-z, 0-9, `-` (unique). Direct and SEO are built in: 409
  `channel_built_in` on edit, activate and deactivate.
- **Tracking link** `GET /api/config/tracking-link?brandId&channelId&path&campaign` (nothing saved). Default format,
  the owner can change it: `https://{site}/{path}?utm_source={code}&utm_medium={code}&utm_campaign={campaign}&aw_brand={brand ID}`.
- **Form settings** `/api/config/form-settings`: one JSON record with a `version` (1). Today only
  `whatsappNote` (always shown, the text can change). **CFG-22, for Module 4:** a request copies the values it needs
  when it is submitted, so later changes never change requests already received.
- **Channel stats** `GET /api/config/channels/stats?from&to&brandId` from `channel_visits_daily` (per channel and day,
  optional brand): totals + a zero-filled series, per day, or per week over 90 days. Nothing writes visits yet (the booking
  forms will). The `dev` profile (local compose stack) adds sample visits once (`DevChannelVisits`); prod never does.
- **Counts** (`productCount`, `requestCount`, `requestCount30d`) are 0 until Modules 3 and 4 fill in `ConfigUsage`.

Other `/api` calls need a logged-in OWNER or MANAGER (401 not logged in, 403 FLEET). Other paths are denied.

## Database migrations

Flyway runs migrations from `src/main/resources/db/migration` on startup.
`V1__baseline.sql` is empty on purpose. Add new files as `V2__description.sql`, `V3__...`, and so on.
Never edit a migration that has already run.

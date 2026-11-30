# Deploy the back office API to the VPS

Server: `atlaswings-api` (77.216.143.181, Ubuntu 24.04, Docker + compose).
App folder: `/opt/backoffice` (the `.env` file is written there by DevOps, mode 600).

## How traffic flows

```
browser → https://api.atlaswings.ma → Caddy (own compose project) → api:8080 (network "edge")
                                                                     api → db (network "backoffice-internal")
```

- Compose project `backoffice`, its own internal network.
- Postgres 18 with a named volume `backoffice-db-data`. Its port is **not** published.
- The API port is **not** published either. Only Caddy reaches it, on the external
  Docker network `edge` (alias `api`). Spring trusts Caddy's `X-Forwarded-*` headers
  (`server.forward-headers-strategy: framework` in the `prod` profile).

Files here:

| File | What it is |
| --- | --- |
| `compose.prod.yaml` | Postgres + API + nightly backup containers |
| `backup.sh` | Nightly backup script (DB at 03:00 Morocco, keep 14 nights; encrypted copy to Cloudflare R2 when set) |
| `RESTORE.md` | Where backups are and how to restore one night (from the VPS or from R2) |
| `.env.example` | Template for the server `.env` file |

## Automatic deploy

One workflow, `.github/workflows/ci-cd.yml` ("CI/CD – Backend"), with 3 stages:

1. **Build & Test (Java 21 / Maven)** (every push and pull request to `main`): `./mvnw -B verify`.
2. **Build & Push Docker image** (only on a push to `main`, after stage 1 passed):
   pushes to GHCR `ghcr.io/atlas-wings/backoffice-backend`, tags `latest` and the short git sha.
3. **Deploy to VPS** (after stage 2): copies `compose.prod.yaml` and `backup.sh` to `/opt/backoffice`, pulls,
   starts and waits until the API is healthy. If not healthy, the job prints the API logs and fails.

The server logs in to GHCR with the job's own short-lived token, pulls, and logs out.
So the image can stay **private** and the server keeps no GHCR password.
(For a manual pull you need a token with `read:packages`.)

## GitHub secrets

Repo `Atlas-Wings/backoffice-backend` → Settings → Secrets and variables → Actions.

| Secret | Value |
| --- | --- |
| `VPS_HOST` | `77.216.143.181` |
| `VPS_USER` | deploy user on the server (e.g. `root`) |
| `VPS_PORT` | `22` (or the SSH port of the server) |
| `VPS_SSH_KEY` | private deploy key (whole file) |
| `VPS_HOST_FINGERPRINT` | `SHA256:...` from `ssh-keygen -lf /etc/ssh/ssh_host_ecdsa_key.pub` |

Use the **ECDSA** host key, not ED25519: the SSH client in the deploy actions (appleboy)
checks the ECDSA key, so an ED25519 fingerprint fails with "host key fingerprint mismatch".

The job uses a GitHub environment named `production`. GitHub creates it on the first run.
You can add "required reviewers" to it later.

## Check it works

```bash
cd /opt/backoffice
docker compose -f compose.prod.yaml ps
curl -s https://api.atlaswings.ma/actuator/health
curl -s https://api.atlaswings.ma/api/ping
```

## First OWNER login

On its first start with an empty database, the API creates the OWNER `admin@atlaswings.ma`
with a random 32-character password and writes it **once** to
`/opt/backoffice/bootstrap/owner-password.txt` (mode 600). The password is never logged.

```bash
cat /opt/backoffice/bootstrap/owner-password.txt   # as root
# log in at https://hub.atlaswings.ma, then:
rm /opt/backoffice/bootstrap/owner-password.txt
```

- The folder `/opt/backoffice/bootstrap` must belong to uid 10001 (the app user in the image),
  mode 700. The deploy job creates it: `install -d -m 700 -o 10001 -g 10001 bootstrap`
  (so `VPS_USER` must be root, or able to chown).
- If an OWNER exists, or the file is still there, the app does nothing.
- Lost the password before the first login? Use "forgot password", or (empty database only)
  delete the user row and the file, then restart the API.

## Daily use

```bash
cd /opt/backoffice
docker compose -f compose.prod.yaml logs -f api      # logs
docker compose -f compose.prod.yaml restart api      # restart
```

Roll back to an older version (use its short git sha):

```bash
cd /opt/backoffice
IMAGE_TAG=abc1234 docker compose -f compose.prod.yaml up -d --wait
```

## Backups

See `backup.sh` and `RESTORE.md`.

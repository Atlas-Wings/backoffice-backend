# Backups and restore

## What is backed up

The `backup` service in `compose.prod.yaml` runs every night at **03:00
Morocco time** (`TZ=Africa/Casablanca`).

1. **On the VPS:** the last **14 nights** in `/opt/backoffice/backups`
   (root only, `chmod 700`):

   ```
   /opt/backoffice/backups/
     backup.log            one line per run (OK or FAILED)
     2026-12-01/
       db.dump             the database (pg_dump custom format, compressed)
   ```

2. **Off the server (Cloudflare R2):** the same files, **encrypted with age**, in
   `<R2_BUCKET>/backoffice/YYYY-MM-DD/db.dump.age`. Kept **30 days**
   (`R2_KEEP_DAYS`). This only runs when the `R2_*` values and
   `BACKUP_AGE_RECIPIENT` are set in `/opt/backoffice/.env`. If not, the log says
   `offsite=skipped`.

The server only has the age **public** key. It can encrypt, it cannot decrypt.
The **private** key is kept off the server by the owner
(`D:\777\Work\AtlasWings\access\backup-age-key.txt` on the admin PC, plus a copy
in the password manager). **Without the private key, the R2 copies cannot be read.**

If the server was off at 03:00, the backup runs as soon as it is back.
A failed backup only writes a `FAILED` line. The app keeps running.
A failed off-server copy writes `offsite=FAILED` on the `OK` line (the local
backup is still fine).

Uploaded files: none yet. When the app gets them, mount their volume at `/files`
in the `backup` service (see the comment there) and each night also gets
`files.tar.gz`.

## Check it works

```bash
cd /opt/backoffice
tail -5 backups/backup.log
ls -l backups/
docker compose -f compose.prod.yaml logs --tail 20 backup
```

Back up right now (replaces today's folder, uploads again to R2 if set):

```bash
docker compose -f compose.prod.yaml exec backup bash /usr/local/bin/backoffice-backup.sh now
```

## Restore one night from the VPS

Run as root on the VPS. Pick the night:

```bash
cd /opt/backoffice
D=2026-12-01            # folder name in /opt/backoffice/backups
ls -l backups/$D
```

### 1. Stop the API and the backup (the database stays on)

```bash
docker compose -f compose.prod.yaml stop api backup
```

### 2. Safety copy of what is there now

```bash
mkdir -p /root/backoffice-before-restore && chmod 700 /root/backoffice-before-restore
docker compose -f compose.prod.yaml exec -T db sh -c \
  'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" --format=custom' \
  > /root/backoffice-before-restore/db.dump
```

### 3. Restore the database

First empty the database (drops ALL current tables, also ones newer than the
backup, so the next app start can run its migrations cleanly), then load the
backup.

```bash
docker compose -f compose.prod.yaml exec -T db sh -c \
  'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1 -c "drop schema public cascade; create schema public;"'
docker compose -f compose.prod.yaml exec -T db sh -c \
  'pg_restore -U "$POSTGRES_USER" -d "$POSTGRES_DB" --no-owner --exit-on-error' \
  < backups/$D/db.dump
```

### 4. Start again and check

```bash
docker compose -f compose.prod.yaml up -d --wait
curl -s https://api.atlaswings.ma/actuator/health/readiness
```

Log in on the app and open a few bookings.

## Restore from Cloudflare R2 (server lost, or local backups gone)

You need: the age **private** key file, and the `.age` file from R2.

### 1. Download the file

Cloudflare dashboard → R2 → the bucket → `backoffice/2026-12-01/` →
`db.dump.age` → Download. (Or with rclone and an R2 token.)

### 2. Decrypt it (on the admin PC, Docker needed)

In PowerShell, in the folder with the downloaded file:

```powershell
docker run --rm -v "${PWD}:/work" -v "D:\777\Work\AtlasWings\access:/key:ro" postgres:18 bash -c "apt-get update -qq && apt-get install -y -qq age >/dev/null && age --decrypt --identity /key/backup-age-key.txt --output /work/db.dump /work/db.dump.age"
```

Check it is a real dump (lists the tables, writes nothing):

```powershell
docker run --rm -v "${PWD}:/work" postgres:18 pg_restore --list /work/db.dump
```

### 3. Put it on the server and restore

Copy it to the (new) server, into `/opt/backoffice/backups/<date>/db.dump`:

```powershell
ssh atlaswings-vps "mkdir -p /opt/backoffice/backups/2026-12-01"
scp db.dump atlaswings-vps:/opt/backoffice/backups/2026-12-01/db.dump
```

Then follow **Restore one night from the VPS** above (steps 1 to 4).
On a brand new server: deploy first (so `db` runs), then restore.

Delete the decrypted `db.dump` from the PC when you are done.

## R2 retention

`backup.sh` deletes copies older than `R2_KEEP_DAYS` (30) days after each upload.
As a second safety net you can also add a lifecycle rule in the Cloudflare
dashboard: R2 → bucket → Settings → Object lifecycle rules → prefix `backoffice/`,
delete objects after **35** days (a little longer than the script, so the
script stays in charge).

## Look inside a backup without touching the app

```bash
docker run --rm -v /opt/backoffice/backups/$D:/bk:ro postgres:18 pg_restore --list /bk/db.dump | head
```

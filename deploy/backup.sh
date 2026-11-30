#!/usr/bin/env bash
# Nightly backup for the back office. Runs inside the "backup" service of compose.prod.yaml.
#
#   bash backoffice-backup.sh        -> loop: back up once a night at BACKUP_HOUR (local time, TZ)
#   bash backoffice-backup.sh now    -> back up once right now, then exit
#
# One folder per night: /backups/YYYY-MM-DD/db.dump
#   db.dump       pg_dump custom format (compressed), restore with pg_restore
#   files.tar.gz  only if a files volume is mounted at /files (none yet, see compose.prod.yaml)
# Keeps the newest BACKUP_KEEP nights here and deletes older ones.
#
# Off-server copy (only when all R2_* values and BACKUP_AGE_RECIPIENT are set):
# each file is encrypted with age (public key only, the private key is NOT on the
# server) and uploaded to Cloudflare R2: <bucket>/backoffice/YYYY-MM-DD/<file>.age
# Copies older than R2_KEEP_DAYS days are deleted from R2.
#
# A failed run only writes a log line. It never stops the app.

BACKUP_DIR=/backups
FILES_DIR=/files
BACKUP_HOUR=${BACKUP_HOUR:-3}
BACKUP_KEEP=${BACKUP_KEEP:-14}
R2_KEEP_DAYS=${R2_KEEP_DAYS:-30}
R2_PREFIX=${R2_PREFIX:-backoffice}
LOG="$BACKUP_DIR/backup.log"

umask 077

log() {
  local line
  line="$(date '+%Y-%m-%d %H:%M:%S %Z') $*"
  echo "$line"
  echo "$line" >> "$LOG" 2>/dev/null || true
}

# --- Off-server copy (Cloudflare R2) ----------------------------------------

# Returns 0 when every R2 value is set. Never prints the values.
offsite_configured() {
  [ -n "${R2_ACCOUNT_ID:-}" ] && [ -n "${R2_ACCESS_KEY_ID:-}" ] \
    && [ -n "${R2_SECRET_ACCESS_KEY:-}" ] && [ -n "${R2_BUCKET:-}" ]
}

# age and rclone are not in the postgres image. Install them once per container
# start, only when the off-server copy is on (Debian packages).
ensure_offsite_tools() {
  command -v age > /dev/null && command -v rclone > /dev/null && return 0
  log "installing age + rclone (first off-server copy since the container started)"
  apt-get update -qq > /dev/null 2>&1 \
    && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq --no-install-recommends \
         age rclone ca-certificates > /dev/null 2>&1
  command -v age > /dev/null && command -v rclone > /dev/null
}

# rclone reads the "r2" remote from these variables (no config file, nothing on disk).
export_rclone_env() {
  export RCLONE_CONFIG_R2_TYPE=s3
  export RCLONE_CONFIG_R2_PROVIDER=Cloudflare
  export RCLONE_CONFIG_R2_ACCESS_KEY_ID="$R2_ACCESS_KEY_ID"
  export RCLONE_CONFIG_R2_SECRET_ACCESS_KEY="$R2_SECRET_ACCESS_KEY"
  # R2_ENDPOINT is only for tests (e.g. a local S3 server). Normally it is built from the account id.
  export RCLONE_CONFIG_R2_ENDPOINT="${R2_ENDPOINT:-https://${R2_ACCOUNT_ID}.r2.cloudflarestorage.com}"
  export RCLONE_CONFIG_R2_REGION=auto
  # The R2 token may only see its own bucket, so do not try to create or list buckets.
  export RCLONE_CONFIG_R2_NO_CHECK_BUCKET=true
  # After each upload rclone 1.60 checks the object with "HEAD ?versionId=...",
  # which R2 does not support (501 Not Implemented). Skip that HEAD: the upload
  # still sends Content-MD5, so R2 itself checks the data.
  export RCLONE_CONFIG_R2_NO_HEAD=true
  # No config file needed (everything is in the variables above).
  export RCLONE_CONFIG=/dev/null
}

# Encrypt + upload one night's folder. Echoes a short status word for the log line.
offsite_copy() {
  local day=$1 dir="$BACKUP_DIR/$1" enc f name
  if ! offsite_configured; then
    log "off-server copy skipped: R2 is not set in .env"
    OFFSITE=skipped
    return 0
  fi
  case "${BACKUP_AGE_RECIPIENT:-}" in
    age1*) ;;
    *) log "off-server copy FAILED: BACKUP_AGE_RECIPIENT is missing or not an age public key"
       OFFSITE=FAILED; return 1 ;;
  esac
  ensure_offsite_tools || { log "off-server copy FAILED: cannot install age/rclone"; OFFSITE=FAILED; return 1; }
  export_rclone_env

  enc="$BACKUP_DIR/.$day.enc"
  rm -rf "$enc" && mkdir -p "$enc" || { log "off-server copy FAILED: cannot create $enc"; OFFSITE=FAILED; return 1; }
  for f in "$dir"/*; do
    [ -f "$f" ] || continue
    name=$(basename "$f")
    age --encrypt --recipient "$BACKUP_AGE_RECIPIENT" --output "$enc/$name.age" "$f" \
      || { log "off-server copy FAILED: age could not encrypt $name"; rm -rf "$enc"; OFFSITE=FAILED; return 1; }
  done
  # copy checks size + checksum of every uploaded file.
  rclone copy --quiet --retries 3 --low-level-retries 5 --contimeout 30s --timeout 5m \
      "$enc" "r2:$R2_BUCKET/$R2_PREFIX/$day" \
    || { log "off-server copy FAILED: upload to R2 failed"; rm -rf "$enc"; OFFSITE=FAILED; return 1; }
  rm -rf "$enc"

  # Retention in R2: delete copies older than R2_KEEP_DAYS days (by upload time).
  rclone delete --quiet --min-age "${R2_KEEP_DAYS}d" "r2:$R2_BUCKET/$R2_PREFIX" \
    || log "warning: could not delete old copies in R2 (the new copy is uploaded)"
  OFFSITE=uploaded
  return 0
}

# --- Local backup ------------------------------------------------------------

# Note: "set -e" is NOT used, because bash ignores it inside "if" / "||".
# Every step checks its own result instead.
run_backup() {
  local day tmp start
  start=$(date +%s)
  day=$(date +%F)
  tmp="$BACKUP_DIR/.$day.partial"

  rm -rf "$tmp" && mkdir -p "$tmp" || { log "cannot create $tmp"; return 1; }

  # PGHOST / PGUSER / PGPASSWORD / PGDATABASE come from the environment.
  pg_dump --format=custom --compress=6 --no-owner --file="$tmp/db.dump" \
    || { log "pg_dump failed"; return 1; }
  # Check the dump can be read back (lists its contents, writes nothing).
  pg_restore --list "$tmp/db.dump" > /dev/null \
    || { log "db.dump is not readable"; return 1; }

  # Hook for later: uploaded files. Mount the files volume read-only at /files
  # (see compose.prod.yaml) and they are backed up too. Nothing to do today.
  if [ -d "$FILES_DIR" ]; then
    tar -czf "$tmp/files.tar.gz" -C "$FILES_DIR" . \
      || { log "tar of $FILES_DIR failed"; return 1; }
  fi

  # Only a complete backup gets the real dated name (replaces an older one
  # from the same day, e.g. after a manual "now" run).
  rm -rf "${BACKUP_DIR:?}/$day" && mv "$tmp" "$BACKUP_DIR/$day" \
    || { log "cannot move $tmp to $BACKUP_DIR/$day"; return 1; }

  # Retention: keep the newest $BACKUP_KEEP dated folders.
  find "$BACKUP_DIR" -mindepth 1 -maxdepth 1 -type d -name '[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]' \
    | sort | head -n -"$BACKUP_KEEP" | xargs -r rm -rf

  # The local backup is done. A failed off-server copy is logged, not fatal.
  OFFSITE=""
  offsite_copy "$day"

  log "OK $day db=$(du -h "$BACKUP_DIR/$day/db.dump" | cut -f1)" \
      "offsite=$OFFSITE took=$(( $(date +%s) - start ))s"
}

backup_once() {
  mkdir -p "$BACKUP_DIR" && chmod 700 "$BACKUP_DIR"
  if run_backup; then
    return 0
  fi
  rm -rf "$BACKUP_DIR/.$(date +%F).partial"
  log "FAILED $(date +%F) (see the lines above in: docker compose logs backup)"
  return 1
}

if [ "${1:-}" = now ]; then
  backup_once
  exit $?
fi

# Stop fast on "docker compose down / up" (SIGTERM), even while sleeping.
trap 'log "stopping"; exit 0' TERM INT

mkdir -p "$BACKUP_DIR" && chmod 700 "$BACKUP_DIR"
if offsite_configured; then where="local + R2 (keep ${R2_KEEP_DAYS} days)"; else where="local only (R2 not set)"; fi
log "started: nightly at $(printf '%02d' "$BACKUP_HOUR"):00 $(date +%Z) ($TZ), keep $BACKUP_KEEP nights, $where"

# Each minute: if it is past BACKUP_HOUR today and today has no backup yet
# (and no try yet today), back up. So a run missed while the container was
# down (e.g. a deploy at 03:00) still happens as soon as it is back.
tried=""
while true; do
  today=$(date +%F)
  hour=$((10#$(date +%H)))
  if [ "$hour" -ge "$BACKUP_HOUR" ] && [ ! -d "$BACKUP_DIR/$today" ] && [ "$tried" != "$today" ]; then
    tried=$today
    backup_once || true
  fi
  sleep 60 &
  wait $!
done

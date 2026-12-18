#!/usr/bin/env bash
# Dumps the database to deploy/backups/campuswari-<timestamp>.sql.gz and keeps the newest 14.
# Run from anywhere:  scripts/backup.sh      Schedule it (see docs/RUNBOOK.md).
# Backups contain personal data: the files are readable by you only. Copy them OFF this machine too.
set -euo pipefail
umask 077
cd "$(dirname "$0")/../deploy"
mkdir -p backups
file="backups/campuswari-$(date +%Y%m%d-%H%M%S).sql.gz"
docker compose exec -T db sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" --no-owner' | gzip > "$file"
# an empty dump means something went wrong
if [ "$(gzip -dc "$file" | wc -c)" -lt 1000 ]; then
  echo "backup looks empty, removing $file" >&2
  rm -f -- "$file"
  exit 1
fi
ls -1t backups/campuswari-*.sql.gz | tail -n +15 | xargs -r rm --
echo "$file"

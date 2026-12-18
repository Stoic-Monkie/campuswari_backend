#!/usr/bin/env bash
# Restores a backup INTO A FRESH, EMPTY DATABASE. It refuses to run over existing tables.
#   scripts/restore.sh deploy/backups/campuswari-20261109-031700.sql.gz
# To replace a live database, stop the API, drop and recreate the database (see docs/RUNBOOK.md), then restore.
set -euo pipefail
[ $# -eq 1 ] && [ -f "$1" ] || { echo "usage: $0 <backup.sql.gz>" >&2; exit 2; }
file="$(realpath "$1")"
cd "$(dirname "$0")/../deploy"
tables=$(docker compose exec -T db sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -tAc "select count(*) from information_schema.tables where table_schema = '"'"'public'"'"'"')
if [ "${tables//[[:space:]]/}" != "0" ]; then
  echo "the database is not empty ($tables tables). Refusing to restore over it." >&2
  exit 1
fi
gzip -dc "$file" | docker compose exec -T db sh -c 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"'
echo "restored $file"

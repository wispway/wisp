#!/usr/bin/env bash
set -euo pipefail

# Usage: ./scripts/restore-db.sh ./backups/wisp-db-20261228T000000Z.sql.gz
if [ $# -ne 1 ] || [ ! -f "$1" ]; then
  echo "Usage: $0 <backup.sql.gz>" >&2
  exit 1
fi

BACKUP_FILE="$1"
gzip -t -- "$BACKUP_FILE"
echo "Restoring '${BACKUP_FILE}' into PostgreSQL..."
# pg_dump --clean includes DROP statements. Never commit a partial stream:
# on decompression failure close stdin without COMMIT; on SQL error exit psql.
{
  printf 'BEGIN;\n'
  gzip -dc -- "$BACKUP_FILE" || exit 1
  printf '\nCOMMIT;\n'
} | docker compose exec -T postgres sh -c 'exec psql -X -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"'
echo "Restore complete."

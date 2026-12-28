#!/usr/bin/env bash
set -euo pipefail

# Restore Wisp PostgreSQL database from a gzipped SQL archive created by backup-db.sh.
# Usage: ./scripts/restore-db.sh ./backups/wisp-db-20261228T000000Z.sql.gz

if [ $# -lt 1 ]; then
  echo "Usage: $0 <backup.sql.gz>" >&2
  exit 1
fi

BACKUP_FILE="$1"
if [ ! -f "$BACKUP_FILE" ]; then
  echo "Backup file not found: $BACKUP_FILE" >&2
  exit 1
fi

if [ -f .env ]; then
  # shellcheck disable=SC1091
  set -a; source .env; set +a
fi

PG_USER="${POSTGRES_USER:-wisp}"
PG_DB="${POSTGRES_DB:-wisp}"

echo "Restoring '${BACKUP_FILE}' into PostgreSQL database '${PG_DB}'..."
gunzip -c "$BACKUP_FILE" | docker compose exec -T postgres psql -v ON_ERROR_STOP=1 -U "$PG_USER" -d "$PG_DB"
echo "Restore complete."

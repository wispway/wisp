#!/usr/bin/env bash
set -euo pipefail

# Backup Wisp PostgreSQL database to a timestamped gzipped SQL archive.
# Usage: ./scripts/backup-db.sh [output_dir]

OUT_DIR="${1:-./backups}"
mkdir -p "$OUT_DIR"

if [ -f .env ]; then
  # shellcheck disable=SC1091
  set -a; source .env; set +a
fi

PG_USER="${POSTGRES_USER:-wisp}"
PG_DB="${POSTGRES_DB:-wisp}"
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
OUT_FILE="${OUT_DIR}/wisp-db-${STAMP}.sql.gz"

echo "Backing up PostgreSQL database '${PG_DB}' to ${OUT_FILE}..."
docker compose exec -T postgres pg_dump -U "$PG_USER" -d "$PG_DB" --clean --if-exists | gzip -9 > "$OUT_FILE"
ls -lh "$OUT_FILE"
echo "Backup complete."

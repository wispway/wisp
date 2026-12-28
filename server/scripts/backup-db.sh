#!/usr/bin/env bash
set -euo pipefail

# Usage: ./scripts/backup-db.sh [output_dir]
OUT_DIR="${1:-./backups}"
mkdir -p -- "$OUT_DIR"
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
OUT_FILE="${OUT_DIR}/wisp-db-${STAMP}.sql.gz"
TMP_FILE="$(mktemp "${OUT_DIR}/.wisp-db.XXXXXXXX")"
trap 'rm -f -- "$TMP_FILE"' EXIT

# Use the running container's Compose environment, not shell-parsed .env text.
echo "Backing up PostgreSQL to ${OUT_FILE}..."
docker compose exec -T postgres sh -c 'exec pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" --clean --if-exists' | gzip -9 > "$TMP_FILE"
# Publish only a completed dump, without replacing a concurrent backup.
ln -- "$TMP_FILE" "$OUT_FILE"
ls -lh -- "$OUT_FILE"
echo "Backup complete."

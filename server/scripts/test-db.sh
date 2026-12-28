#!/usr/bin/env bash
# Exercise backup publication and restore framing without contacting Docker.
set -euo pipefail
scripts="$(cd "$(dirname "$0")" && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf -- "$tmp"' EXIT
cd "$tmp"

docker() {
  case "$*" in
    *pg_dump*) printf 'SELECT 1;\n'; return "${dump_status:-0}" ;;
    *psql*) cat > restored.sql ;;
    *) return 2 ;;
  esac
}
date() { echo fixed; }
export -f docker date

if dump_status=1 bash "$scripts/backup-db.sh"; then exit 1; fi
[[ -z "$(ls -A backups)" ]]
bash "$scripts/backup-db.sh"
archive=backups/wisp-db-fixed.sql.gz
[[ -s "$archive" ]]
if bash "$scripts/backup-db.sh"; then exit 1; fi
printf 'not gzip' > broken.gz
if bash "$scripts/restore-db.sh" broken.gz; then exit 1; fi
[[ ! -f restored.sql ]]
bash "$scripts/restore-db.sh" "$archive"
[[ "$(head -1 restored.sql)" = 'BEGIN;' ]]
grep -q '^SELECT 1;$' restored.sql
[[ "$(tail -1 restored.sql)" = 'COMMIT;' ]]

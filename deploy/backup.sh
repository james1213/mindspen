#!/usr/bin/env bash
# Kopia zapasowa: zrzut bazy + pliki → restic (szyfrowane, poza VPS).
# Uruchamiane codziennie z crona (patrz README). Ręcznie:  ./backup.sh
set -euo pipefail
cd "$(dirname "$0")"
source ./lib.sh
load_env

: "${RESTIC_REPOSITORY:?Ustaw RESTIC_REPOSITORY w .env}"
: "${RESTIC_PASSWORD:?Ustaw RESTIC_PASSWORD w .env}"

mkdir -p backups
# Spójny zrzut działającej bazy (format custom = kompresja + pg_restore)
docker compose exec -T db pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" --format=custom > backups/mindspen.dump.part
mv backups/mindspen.dump.part backups/mindspen.dump

restic backup --tag mindspen --host mindspen backups/mindspen.dump data/blobs
restic forget --tag mindspen --host mindspen --keep-daily 7 --keep-weekly 5 --keep-monthly 12 --prune

# Opcjonalnie: sygnał „kopia się udała” (np. healthchecks.io) — brak sygnału = alert e-mailem
if [ -n "${BACKUP_PING_URL:-}" ]; then curl -fsS -m 10 --retry 3 "$BACKUP_PING_URL" > /dev/null; fi
echo "$(date -Is) kopia zapasowa OK"

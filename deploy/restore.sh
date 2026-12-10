#!/usr/bin/env bash
# Przywracanie z kopii zapasowej:  ./restore.sh            (najnowsza kopia)
#                                 ./restore.sh <id-kopii>  (lista: restic snapshots)
# ZASTĘPUJE obecną bazę i pliki danymi z kopii.
set -euo pipefail
cd "$(dirname "$0")"
source ./lib.sh
load_env

: "${RESTIC_REPOSITORY:?Ustaw RESTIC_REPOSITORY w .env}"
: "${RESTIC_PASSWORD:?Ustaw RESTIC_PASSWORD w .env}"
snapshot="${1:-latest}"

restic snapshots --tag mindspen
read -r -p "Przywrócić kopię '$snapshot'? Obecna baza i pliki zostaną ZASTĄPIONE. Wpisz TAK: " answer
[ "$answer" = "TAK" ] || { echo "Przerwano."; exit 1; }

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
restic restore "$snapshot" --tag mindspen --host mindspen --target "$tmp"
dump="$(find "$tmp" -name mindspen.dump -type f | head -n 1)"
blobs="$(find "$tmp" -type d -path '*/data/blobs' | head -n 1)"
[ -n "$dump" ] || { echo "W kopii nie ma zrzutu bazy"; exit 1; }

docker compose stop server
docker compose exec -T db pg_restore -U "$POSTGRES_USER" -d "$POSTGRES_DB" --clean --if-exists --no-owner < "$dump"
if [ -n "$blobs" ]; then
  mkdir -p data/blobs
  rsync -a --delete "$blobs/" data/blobs/
  chown -R 10001:10001 data/blobs
fi
docker compose start server
echo "Przywrócono kopię '$snapshot'. Urządzenia same dociągną zmiany przy następnej synchronizacji."

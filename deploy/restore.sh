#!/usr/bin/env bash
# Przywracanie z kopii zapasowej:  ./restore.sh            (najnowsza kopia)
#                                 ./restore.sh <id-kopii>  (lista: restic snapshots)
# ZASTĘPUJE obecną bazę i pliki danymi z kopii. Urządzenia pobierają potem przywrócony stan od początku,
# więc zmiany nowsze niż kopia znikają także z nich.
set -euo pipefail
cd "$(dirname "$0")"
source ./lib.sh
load_env

: "${RESTIC_REPOSITORY:?Ustaw RESTIC_REPOSITORY w .env}"
: "${RESTIC_PASSWORD:?Ustaw RESTIC_PASSWORD w .env}"
snapshot="${1:-latest}"

restic snapshots --tag mindspen
echo "Zmiany nowsze niż kopia znikną z serwera, a po synchronizacji także z telefonów i komputerów."
echo "Jeśli są gdzieś potrzebne, najpierw skopiuj je poza aplikację (na urządzeniu bez internetu)."
read -r -p "Przywrócić kopię '$snapshot'? Obecna baza i pliki zostaną ZASTĄPIONE. Wpisz TAK: " answer
[ "$answer" = "TAK" ] || { echo "Przerwano."; exit 1; }

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
restic restore "$snapshot" --tag mindspen --host mindspen --target "$tmp"
dump="$(find "$tmp" -name mindspen.dump -type f | head -n 1)"
blobs="$(find "$tmp" -type d -path '*/data/blobs' | head -n 1)"
[ -n "$dump" ] || { echo "W kopii nie ma zrzutu bazy"; exit 1; }

trap 'echo "BŁĄD: przywracanie przerwane, serwer jest zatrzymany. Usuń przyczynę i uruchom skrypt jeszcze raz."' ERR
docker compose stop server
docker compose exec -T db pg_restore -U "$POSTGRES_USER" -d "$POSTGRES_DB" --clean --if-exists --no-owner < "$dump"
# Nowe numery zmian — bez tego urządzenia nie zauważyłyby cofnięcia bazy (opis w pliku SQL)
docker compose exec -T db psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -q -v ON_ERROR_STOP=1 --single-transaction < after-restore.sql
if [ -n "$blobs" ]; then
  mkdir -p data/blobs
  rsync -a --delete "$blobs/" data/blobs/
  chown -R 10001:10001 data/blobs
fi
docker compose start server
echo "Przywrócono kopię '$snapshot'. Urządzenia same pobiorą przywrócony stan (niektóre mogą poprosić o zalogowanie)."

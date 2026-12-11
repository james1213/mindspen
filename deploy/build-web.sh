#!/usr/bin/env bash
# Buduje aplikację webową (web/) w kontenerze Node i kopiuje ją do katalogu nginx.
# Użycie:  ./build-web.sh            (domyślnie /var/www/mindspen)
#          ./build-web.sh /inny/katalog
set -euo pipefail
cd "$(dirname "$0")"
TARGET="${1:-/var/www/mindspen}"
WEB="$(cd ../web && pwd)"

docker run --rm -u "$(id -u):$(id -g)" -e HOME=/tmp -v "$WEB:/app" -w /app node:22-alpine \
  sh -c "npm ci --no-audit --no-fund && npm run build"

if [ ! -w "$TARGET" ]; then
  echo "Brak zapisu do $TARGET — utwórz go: sudo mkdir -p $TARGET && sudo chown $USER $TARGET" >&2
  exit 1
fi
# Najpierw pliki z odciskiem (assets), na końcu index.html i service worker — otwarte karty nie trafią na brakujące pliki.
# Stare assets zostają (bez --delete), żeby karta z poprzednią wersją mogła jeszcze doładować swoje pliki.
rsync -a "$WEB/dist/assets/" "$TARGET/assets/"
rsync -a --exclude assets "$WEB/dist/" "$TARGET/"
find "$TARGET/assets" -type f -mtime +30 -delete   # pliki wersji sprzed miesiąca nie są już potrzebne
echo "Aplikacja webowa zaktualizowana w $TARGET"

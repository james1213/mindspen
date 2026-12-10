#!/usr/bin/env bash
# Aktualizacja do najnowszej wersji z gita:  ./update.sh
set -euo pipefail
cd "$(dirname "$0")"
git pull --ff-only
docker compose up -d --build
# Strona / aplikacja webowa dla nginx (katalog należy do użytkownika — patrz README)
if [ -d /var/www/notatki ] && [ -w /var/www/notatki ]; then rsync -a --delete site/ /var/www/notatki/; fi
docker image prune -f > /dev/null
docker compose ps

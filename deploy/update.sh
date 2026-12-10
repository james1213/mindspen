#!/usr/bin/env bash
# Aktualizacja do najnowszej wersji z gita:  ./update.sh
set -euo pipefail
cd "$(dirname "$0")"
git pull --ff-only
docker compose up -d --build
# Strona / aplikacja webowa dla nginx (katalog należy do użytkownika — patrz README)
if [ -d /var/www/mindspen ] && [ -w /var/www/mindspen ]; then rsync -a --delete site/ /var/www/mindspen/; fi
docker image prune -f > /dev/null
docker compose ps

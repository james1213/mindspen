#!/usr/bin/env bash
# Aktualizacja do najnowszej wersji z gita:  ./update.sh
set -euo pipefail
cd "$(dirname "$0")"
git pull --ff-only
docker compose up -d --build
# Aplikacja webowa: budowanie w kontenerze Node (bez instalowania Node na VPS), potem kopia dla nginx
./build-web.sh
docker image prune -f > /dev/null
docker compose ps

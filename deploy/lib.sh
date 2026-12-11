# Wspólne funkcje skryptów (dołączane przez source, nie uruchamiane bezpośrednio).

# Wczytuje wybrane zmienne z .env bez wykonywania pliku jako skryptu.
load_env() {
  [ -f .env ] || { echo "Brak pliku .env (wzór: .env.example)"; exit 1; }
  local line key value
  # Podział na pierwszym „=” ręcznie: `IFS='=' read` obcina pojedynczy „=” na końcu wartości (base64!)
  while IFS= read -r line; do
    key="${line%%=*}"
    value="${line#*=}"
    case "$key" in
      POSTGRES_DB|POSTGRES_USER|RESTIC_REPOSITORY|RESTIC_PASSWORD|BACKUP_PING_URL|AWS_ACCESS_KEY_ID|AWS_SECRET_ACCESS_KEY|B2_ACCOUNT_ID|B2_ACCOUNT_KEY)
        export "$key=$value" ;;
    esac
  done < <(grep -E '^[A-Z0-9_]+=' .env)
  export POSTGRES_DB="${POSTGRES_DB:-mindspen}" POSTGRES_USER="${POSTGRES_USER:-mindspen}"
}

# Serwer — wersja 0.1

Java 21, Spring Boot 4.2, PostgreSQL 18. Implementuje kontrakt z [`../api`](../api/README.md).

## Uruchomienie lokalne (bez Dockera)

```powershell
./gradlew bootTestRun
```

- Startuje wbudowany PostgreSQL (dane w `server/.dev-db`, port 54329) i serwer na porcie **8080**.
  Inny port: `$env:PORT = "18080"; ./gradlew bootTestRun`.
- Przy pierwszym starcie tworzy konto administratora do lokalnych testów — dane są w
  [`src/test/java/pl/notatki/server/DevServer.java`](src/test/java/pl/notatki/server/DevServer.java)
  (można je zmienić zmiennymi `ADMIN_EMAIL` / `ADMIN_PASSWORD`).
- Zatrzymanie: `Ctrl+C`. Jeśli proces zostanie zabity inaczej i przy kolejnym starcie port 54329 jest zajęty,
  zatrzymaj pozostały PostgreSQL: `pg_ctl -D server/.dev-db stop`.
- Pełny reset bazy: usuń katalog `server/.dev-db`.

## Testy

```powershell
./gradlew test
```

| Test | Co sprawdza |
|---|---|
| `FractionalIndexTest`, `DerivedIdsTest` | zgodność z wektorami z `api/fixtures` |
| `SyncEngineFixturesTest` | wszystkie scenariusze `api/fixtures/sync` na magazynie w pamięci |
| `JdbcSyncEngineFixturesTest` | te same scenariusze na prawdziwym PostgreSQL |
| `ApiFlowTest` | pełna ścieżka przez HTTP: logowanie, zaproszenia, rejestracja, push/pull, uprawnienia, odświeżanie i kradzież tokenu, sesje, zmiana hasła |

PostgreSQL w testach uruchamia się sam (biblioteka zonky embedded-postgres) — Docker nie jest potrzebny.

## Konfiguracja (zmienne środowiskowe)

| Zmienna | Domyślnie | Opis |
|---|---|---|
| `DATABASE_URL` | `jdbc:postgresql://localhost:5432/notatki` | adres bazy |
| `DATABASE_USER`, `DATABASE_PASSWORD` | `notatki` | dane dostępowe do bazy |
| `JWT_SECRET` | — | **wymagany na produkcji**: min. 32 losowe bajty w Base64 (`openssl rand -base64 32`) |
| `PUBLIC_URL` | `http://localhost:5173` | adres aplikacji webowej (linki w zaproszeniach) |
| `COOKIE_SECURE` | `true` | `false` tylko lokalnie bez HTTPS |
| `ADMIN_EMAIL`, `ADMIN_PASSWORD`, `ADMIN_DISPLAY_NAME` | — | pierwsze konto administratora (tylko gdy baza nie ma użytkowników) |
| `PORT` | `8080` | port HTTP |

## Budowa kodu

```
pl.notatki.server
├── sync/       silnik synchronizacji (SyncEngine — port api/tools/sync-model.mjs), magazyn w PostgreSQL,
│               indeksy ułamkowe, wyliczane UUID, walidacja łatek, endpointy /sync
├── auth/       logowanie, rejestracja, sesje urządzeń, rotacja refresh tokenów
├── user/       konta i profil (/me)
├── invite/     zaproszenia (/invites)
├── security/   JWT, filtr aktywnej sesji, limit prób
├── error/      Problem Details z polem `code`
└── system/     /health, konto administratora przy pierwszym starcie
```

Najważniejsze decyzje:

- **Wszystkie synchronizowane rekordy w jednej tabeli `records`**: pola encji w `jsonb`, meta w kolumnach.
  Serwer nie interpretuje treści notatek; kolumny pomocnicze (`scope_notebook_id`, `owner_id`, `note_id`,
  `position COLLATE "C"`) służą tylko uprawnieniom i zapytaniom.
- **Zapisy synchronizacji są serializowane** blokadą doradczą PostgreSQL, więc `seq` rośnie w kolejności
  commitów i `pull` nigdy nie przeskoczy zmiany. Pull czyta jedną migawkę (`REPEATABLE READ`).
- **Refresh tokeny są jednorazowe**; ponowne użycie starego tokenu kończy całą sesję (ochrona przed kradzieżą).
  Klient musi więc odświeżać tokeny po kolei, nigdy dwoma równoległymi żądaniami.
- Access token jest sprawdzany także pod kątem aktywnej sesji — zdalne wylogowanie działa od razu.
- DTO są pisane ręcznie, a zgodność z kontraktem pilnują testy na `api/fixtures`.

## Jeszcze nie zrobione

- Udostępnianie notatników: `/notebooks/{id}/members`.
- Pliki: `/blobs/{sha256}` (MinIO / S3).
- Powiadomienia WebSocket `/sync/ws`.
- Sprzątanie: tombstones po 90 dniach (i odpowiedź `410`), `processed_ops` po 30 dniach, nieużywane pliki.
- Automatyczna walidacja odpowiedzi HTTP względem `openapi.yaml` w testach.
- CORS dla aplikacji na Windows (Tauri).
- Docker Compose i wdrożenie na VPS (`deploy/`).

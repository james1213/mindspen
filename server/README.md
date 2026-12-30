# Serwer — wersja 0.3

Java 21, Spring Boot 4.2, PostgreSQL 18. Implementuje kontrakt z [`../api`](../api/README.md).

## Uruchomienie lokalne (bez Dockera)

```powershell
./gradlew bootTestRun
```

- Startuje wbudowany PostgreSQL (dane w `server/.dev-db`, port 54329) i serwer na porcie **8080**.
  Pliki (załączniki) trafiają do `server/.dev-blobs`.
  Inny port: `$env:PORT = "18080"; ./gradlew bootTestRun`.
- Przy pierwszym starcie tworzy konto administratora do lokalnych testów — dane są w
  [`src/test/java/app/mindspen/server/DevServer.java`](src/test/java/app/mindspen/server/DevServer.java)
  (można je zmienić zmiennymi `ADMIN_EMAIL` / `ADMIN_PASSWORD`).
- Zatrzymanie: `Ctrl+C`. Jeśli proces zostanie zabity inaczej i przy kolejnym starcie port 54329 jest zajęty,
  zatrzymaj pozostały PostgreSQL: `pg_ctl -D server/.dev-db stop`.
- Pełny reset: usuń katalogi `server/.dev-db` i `server/.dev-blobs`.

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
| `SharingAndFilesTest` | udostępnianie notatników i role, backfill, utrata dostępu po przeniesieniu notatki, pliki (deduplikacja, skrót, limit, dostęp), sprzątanie i `410` |
| `NoteSharingTest` | udostępnianie pojedynczej notatki: kto co widzi i może zmienić, odebranie dostępu i rezygnacja, przeniesienie, pliki, starsze wersje aplikacji |
| `CreateUserTest` | konto założone od ręki przez administratora: działa od razu, bez poczty, tylko dla administratora |
| `MailTest` | poczta na próbnym serwerze SMTP: zaproszenia, kod potwierdzający adres, „Nie pamiętam hasła”, limity, awaria poczty |
| `PasswordResetTest` | link do zmiany hasła: tylko administrator, jednorazowość, ważność, zastąpienie nowszym, koniec sesji, limit prób |
| `EraseDataTest` | usunięcie wszystkich danych użytkownika: co znika, co zostaje, brak treści w bazie, kolejność dla innych urządzeń, 55 tys. rekordów w jednej transakcji |
| `WebSocketTest` | powiadomienia tylko o widocznych zmianach, ping, odrzucenie złego tokenu, zamknięcie po wylogowaniu |

PostgreSQL w testach uruchamia się sam (biblioteka zonky embedded-postgres) — Docker nie jest potrzebny.

**Każda odpowiedź HTTP w testach jest sprawdzana względem [`api/openapi.yaml`](../api/openapi.yaml)**
(status, typ treści, schemat JSON — `support/Contract.java`). Niezgodność serwera z kontraktem kończy test błędem.

## Konfiguracja (zmienne środowiskowe)

| Zmienna | Domyślnie | Opis |
|---|---|---|
| `DATABASE_URL` | `jdbc:postgresql://localhost:5432/mindspen` | adres bazy |
| `DATABASE_USER`, `DATABASE_PASSWORD` | `notatki` | dane dostępowe do bazy |
| `JWT_SECRET` | — | **wymagany na produkcji**: min. 32 losowe bajty w Base64 (`openssl rand -base64 32`) |
| `PUBLIC_URL` | `http://localhost:5173` | adres aplikacji webowej (linki w zaproszeniach) |
| `COOKIE_SECURE` | `true` | `false` tylko lokalnie bez HTTPS |
| `ADMIN_EMAIL`, `ADMIN_PASSWORD`, `ADMIN_DISPLAY_NAME` | — | pierwsze konto administratora (tylko gdy baza nie ma użytkowników) |
| `PORT` | `8080` | port HTTP |
| `BLOBS_DIR` | `./data/blobs` | katalog na pliki (załączniki, obrazy) — **uwzględnij w kopiach zapasowych** |
| `BLOBS_MAX_SIZE` | `100MB` | maksymalny rozmiar jednego pliku |
| `CORS_ORIGINS` | — | dodatkowe źródła dla CORS i WebSocket (po przecinku); aplikacja Windows jest dozwolona zawsze |

## Budowa kodu

```
app.mindspen.server
├── sync/       silnik synchronizacji (SyncEngine — port api/tools/sync-model.mjs), magazyn w PostgreSQL,
│               indeksy ułamkowe, wyliczane UUID, walidacja łatek, endpointy /sync
│   └── ws/     powiadomienia WebSocket /sync/ws
├── notebook/   udostępnianie notatników (/notebooks/{id}/members)
├── note/       udostępnianie pojedynczych notatek (/notes/{id}/members)
├── mail/       wysyłka wiadomości (SMTP) i ich treści
├── blob/       pliki na dysku (/blobs/{sha256})
├── auth/       logowanie, rejestracja, sesje urządzeń, rotacja refresh tokenów
├── user/       konta i profil (/me)
├── invite/     zaproszenia (/invites)
├── security/   JWT, filtr aktywnej sesji, limit prób
├── error/      Problem Details z polem `code`
└── system/     /health, konto administratora przy pierwszym starcie, nocne sprzątanie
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
- **Pliki leżą na dysku** (`BLOBS_DIR`, układ `ab/cd/abcd…`), w bazie tylko metadane. Dla rodziny na jednym VPS
  to prostsze niż MinIO, a kopię zapasową robi się razem z bazą. Przy przenosinach do chmury wystarczy
  dopisać implementację S3 w `blob/`.
- **WebSocket tylko powiadamia**: po każdym zatwierdzonym zapisie (z opóźnieniem ~200 ms) serwer sprawdza dla
  każdego połączenia, czy są nowe widoczne zmiany, i wysyła `{"type":"changed","cursor":N}`.
- **Sprzątanie** codziennie o 3:30 (`mindspen.maintenance-cron`): tombstones i wpisy utraty dostępu > 90 dni
  (kursor sprzed nich → `410`), wyniki push > 30 dni, pliki bez załącznika > 7 dni.

## Obraz Dockera

`server/Dockerfile` buduje `app.jar` w kontenerze i uruchamia go jako użytkownik bez uprawnień roota
(UID 10001, pliki w `/data/blobs`). Wdrożenie: [deploy/README.md](../deploy/README.md).

## Jeszcze nie zrobione

- Przechowywanie plików w S3 (przy przenosinach do chmury).

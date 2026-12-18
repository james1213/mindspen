# Mind's Pen

**Mind's Pen** to szybka aplikacja do notatek dla mnie i rodziny — alternatywa dla Evernote.
Najważniejsze założenia:

- **Błyskawiczny zapis**, zwłaszcza na telefonie: zero decyzji, zero czekania, autozapis.
- **Local-first**: każda notatka zapisuje się najpierw na urządzeniu, synchronizacja działa w tle i offline.
- **Prosty, intuicyjny interfejs.**
- Tekst z formatowaniem, listy zadań, obrazy i załączniki; synchronizacja między urządzeniami i wspólne notatniki rodzinne.
- Dane na własnym serwerze (VPS), z możliwością przeniesienia do chmury i upublicznienia w przyszłości.

## Struktura repozytorium

| Katalog | Zawartość | Technologia | Status |
|---|---|---|---|
| [`api/`](api/README.md) | **Kontrakt**: model danych, protokół synchronizacji, `openapi.yaml`, wspólne przypadki testowe | OpenAPI 3.0, JSON | ✅ wersja 0.1 |
| [`server/`](server/README.md) | API, logowanie, synchronizacja, pliki | Java 21, Spring Boot 4, PostgreSQL 18 | ✅ wersja 0.4 (tytuł notatki) |
| [`android/`](android/README.md) | Aplikacja na Androida z szybkim zapisem (skrót, kafelek, „Udostępnij”) | Kotlin, Jetpack Compose, Room, WorkManager | 🚧 wersja 0.5 (formatowanie, Cofnij/Ponów, linki, przeciąganie) |
| [`web/`](web/README.md) | Aplikacja webowa (PWA), wspólna z wersją na Windows | TypeScript, React, Vite, IndexedDB | 🚧 wersja 0.5 (Cofnij/Ponów, linki, przeciąganie) |
| [`desktop/`](desktop/README.md) | Aplikacja na Windows z lokalną bazą, z kodem z `web/` | Tauri 2, Rust | ✅ wersja 0.9 |
| [`deploy/`](deploy/README.md) | Wdrożenie na VPS | Docker Compose, PostgreSQL 18, nginx + certbot, restic | ✅ gotowe do uruchomienia |

## Kolejność prac

1. Kontrakt API (`api/`)
2. Serwer
3. Android
4. Web
5. Wdrożenie na VPS
6. Obrazy i załączniki, import z Evernote, OCR
7. Windows

## Budowanie aplikacji

- **Windows** (instalator `.exe`): [desktop/README.md](desktop/README.md#jak-zbudować-instalator)
- **Android** (plik `.apk`): [deploy/README.md](deploy/README.md#7-telefon), rozdział 7
- **Serwer i wersja webowa** na VPS: [deploy/README.md](deploy/README.md#9-aktualizacje), rozdział 9 (`./deploy/update.sh`)

Szczegóły modelu danych i synchronizacji: [api/README.md](api/README.md).

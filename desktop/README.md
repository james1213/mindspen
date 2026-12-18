# Mind's Pen — Windows

Aplikacja na Windows 10/11 (Tauri 2). Interfejs, baza i synchronizacja to ten sam kod co w [`web/`](../web/README.md),
zbudowany z `--mode desktop` i spakowany do środka; część natywna w Ruście jest mała
([`src-tauri/src/lib.rs`](src-tauri/src/lib.rs)).

## Co robi inaczej niż wersja w przeglądarce

- **Uruchamia się i działa bez internetu** — cała aplikacja i komplet notatek są na komputerze.
- **Lokalna baza** (IndexedDB) w `%LOCALAPPDATA%\app.mindspen.desktop`, niezależna od przeglądarek: czyszczenie
  historii w Chrome czy Edge jej nie rusza. Jak na Androidzie: teksty wszystkich notatek od razu, pliki przy pierwszym otwarciu.
- **Refresh token w Menedżerze poświadczeń Windows** (`app.mindspen.desktop`), nie w plikach aplikacji.
- **Win+Alt+N** — nowa notatka z dowolnego programu (dopóki aplikacja działa).
- Zamknięcie okna: przy pierwszym razie pyta, czy działać dalej w tle (ikona obok zegara), czy kończyć całkiem;
  zmiana w menu pod imieniem. Przy kończeniu aplikacja dosyła jeszcze niewysłane zmiany (najwyżej 5 s).
- Adres serwera i zaproszenie wpisuje się na ekranie logowania (domyślnie `mindspen.com`).
- Linki z notatek otwierają się w domyślnej przeglądarce; tylko `http(s)`.

Serwer musi być w wersji co najmniej **0.8.0** — od niej wpuszcza aplikację Windows (źródło `https://tauri.localhost`).

## Wymagania do budowania

- Node.js 20+, zależności w `web/` (`npm ci`)
- [Rust](https://rustup.rs) (`winget install Rustlang.Rustup`)
- Visual Studio Build Tools 2022 ze składnikiem „Programowanie aplikacji klasycznych w C++”

## Budowanie instalatora

W katalogu `desktop/`:

```powershell
npm ci
```
```powershell
npm run build
```

Instalator: `src-tauri\target\release\bundle\nsis\Mind's Pen_<wersja>_x64-setup.exe`. Instaluje się na koncie
użytkownika, bez uprawnień administratora. Numer wersji jest wspólny z wersją webową (`web/package.json`).

Instalator nie jest podpisany certyfikatem, więc przy pierwszym uruchomieniu Windows SmartScreen może ostrzec
(„Więcej informacji” → „Uruchom mimo to”). Nowszą wersję instaluje się na wierzch; notatki i logowanie zostają.

## Praca nad kodem

Serwer deweloperski ([`server/`](../server/README.md)) i w `desktop/`:

```powershell
npm run dev
```

Na ekranie logowania zmień serwer na `http://localhost:8080` (HTTP jest dozwolone tylko dla tego komputera).
Testy części natywnej: `cargo test` w `src-tauri/`.

## Na później

- Automatyczne aktualizacje (wymagają podpisywania i miejsca na pliki), podpis instalatora, start z systemem.

# Mind's Pen — Windows

Aplikacja na Windows 10/11 (Tauri 2). Interfejs, baza i synchronizacja to ten sam kod co w [`web/`](../web/README.md),
zbudowany z `--mode desktop` i spakowany do środka; część natywna w Ruście jest mała
([`src-tauri/src/lib.rs`](src-tauri/src/lib.rs)).

## Co robi inaczej niż wersja w przeglądarce

- **Uruchamia się i działa bez internetu** — cała aplikacja i komplet notatek są na komputerze.
- **Lokalna baza** (IndexedDB) domyślnie w `%LOCALAPPDATA%\app.mindspen.desktop`, niezależna od przeglądarek: czyszczenie
  historii w Chrome czy Edge jej nie rusza. Folder można wybrać — patrz [niżej](#folder-z-danymi). Jak na Androidzie: teksty wszystkich notatek od razu, pliki przy pierwszym otwarciu.
- **Refresh token w Menedżerze poświadczeń Windows** (`app.mindspen.desktop`), nie w plikach aplikacji.
- **Win+Alt+N** — nowa notatka z dowolnego programu (dopóki aplikacja działa). Ten i pozostałe skróty można zmienić:
  menu pod imieniem → **Skróty klawiszowe…**.
- Zamknięcie okna: przy pierwszym razie pyta, czy działać dalej w tle (ikona obok zegara), czy kończyć całkiem;
  zmiana w menu pod imieniem. Przy kończeniu aplikacja dosyła jeszcze niewysłane zmiany (najwyżej 5 s).
- Adres serwera i zaproszenie wpisuje się na ekranie logowania (domyślnie `mindspen.com`).
- Linki z notatek otwierają się w domyślnej przeglądarce; tylko `http(s)`.

Serwer musi być w wersji co najmniej **0.8.0** — od niej wpuszcza aplikację Windows (źródło `https://tauri.localhost`).

## Folder z danymi

Wybiera się go w instalatorze (strona „Folder z notatkami”) albo później w aplikacji: menu pod imieniem →
**Folder z danymi…**. We wskazanym miejscu powstaje podfolder `MindsPen-dane`, a w nim `EBWebView` — profil WebView2
(silnika Microsoft Edge). Ważne są w nim `Default\IndexedDB` (notatki, zmiany do wysłania, otwierane pliki)
i `Default\Local Storage` (ustawienia); reszta to pliki pomocnicze silnika. Przenosi się zawsze całość.

- **Przenoszenie** robi aplikacja przy zamkniętym oknie, logowanie i ustawienia zostają. Na tym samym dysku to chwila
  (zmiana nazwy folderu), na inny dysk pliki są kopiowane z paskiem postępu. Oryginał znika dopiero po sprawdzeniu
  kopii i zapisaniu nowego miejsca; przerwane przenoszenie (np. brak prądu) dokańcza następne uruchomienie.
- **Nie przyjmuje** dysków sieciowych ani folderów OneDrive i Dysku Google — mogłyby uszkodzić bazę — oraz folderu,
  w którym są już inne dane Mind's Pen.
- **Gdy folderu nie ma** (odłączony dysk), aplikacja pyta, co zrobić, zamiast zaczynać od pustej bazy.
- **Odinstalowanie** zostawia dane, chyba że zaznaczysz ich usunięcie; wtedy znika `EBWebView` także z wybranego folderu.

Ustawienie jest w rejestrze: `HKCU\Software\app.mindspen.desktop` (`DataDir`; `PendingDataDir` — przenoszenie do zrobienia).
Kod: [`location.rs`](src-tauri/src/location.rs), strona instalatora: [`nsis/hooks.nsh`](src-tauri/nsis/hooks.nsh)
(musi być zapisana w UTF-8 z BOM).

## Jak zbudować instalator

Budować trzeba na Windows 10/11 (64-bit). Polecenia są dla PowerShella.

### 1. Narzędzia (tylko za pierwszym razem)

**Node.js 20 lub nowszy:**

```powershell
winget install OpenJS.NodeJS.LTS
```

**Rust:**

```powershell
winget install Rustlang.Rustup
```

**Kompilator C++ i Windows SDK** (Visual Studio Build Tools 2022, kilka GB, prosi o zgodę administratora):

```powershell
winget install Microsoft.VisualStudio.2022.BuildTools --override "--wait --passive --add Microsoft.VisualStudio.Workload.VCTools --includeRecommended"
```

Potem **zamknij i otwórz PowerShella na nowo** — inaczej nie zobaczy świeżo zainstalowanych programów — i sprawdź:

```powershell
node --version; rustc --version
```

### 2. Pobranie zależności

W głównym katalogu projektu (za pierwszym razem i po każdym `git pull`, który zmienił `package-lock.json`):

```powershell
npm --prefix web ci
```
```powershell
npm --prefix desktop ci
```

### 3. Numer wersji

Jest wspólny z wersją webową i bierze się z `web/package.json`. Przed wydaniem nowej wersji podnieś go, np.:

```powershell
npm --prefix web version 0.9.3 --no-git-tag-version
```

### 4. Budowanie

```powershell
npm --prefix desktop run build
```

To jedno polecenie buduje interfejs z `web/`, część w Ruście i instalator. Za pierwszym razem pobiera biblioteki
i trwa kilka minut, następne razy 1–2 minuty. Katalog `desktop/src-tauri/target` zajmuje wtedy kilka GB; można go
usunąć, następne budowanie utworzy go od nowa.

### 5. Gotowy plik

`Mind's Pen_<wersja>_x64-setup.exe` (ok. 1,5 MB) w katalogu:

```powershell
explorer desktop\src-tauri\target\release\bundle\nsis
```

Ten jeden plik wystarczy skopiować na inny komputer. Przed instalacją nowszej wersji zakończ działającą aplikację
(ikona obok zegara → **Zakończ**), potem zainstaluj na wierzch — notatki i logowanie zostają. Instaluje się na koncie
użytkownika, bez uprawnień administratora.

Instalator nie jest podpisany certyfikatem, więc Windows SmartScreen może ostrzec: „Więcej informacji” →
„Uruchom mimo to”.

### Gdy coś nie działa

| Objaw | Co zrobić |
|---|---|
| `cargo` / `rustc` nie jest rozpoznawany, `failed to run 'cargo metadata'` | otwórz PowerShella na nowo; jeśli dalej tak samo — zainstaluj Rusta (krok 1) |
| `linker 'link.exe' not found` | brakuje kompilatora C++ (krok 1) |
| `tauri` albo `vite` nie jest rozpoznawany | brakuje zależności (krok 2) |
| nie da się nadpisać `mindspen.exe` (odmowa dostępu) | zakończ aplikację uruchomioną z katalogu `target` |
| `npm.ps1 cannot be loaded` (wykonywanie skryptów wyłączone) | pisz `npm.cmd` zamiast `npm` |
| aplikacja: „Brak połączenia z serwerem”, choć strona działa | serwer jest starszy niż 0.8.0 — zaktualizuj VPS (`./deploy/update.sh`) |

## Praca nad kodem

Uruchom serwer deweloperski ([`server/`](../server/README.md)), a potem w głównym katalogu projektu:

```powershell
npm --prefix desktop run dev
```

Na ekranie logowania zmień serwer na `http://localhost:8080` (HTTP jest dozwolone tylko dla tego komputera).
Testy części natywnej: `cargo test` w `src-tauri/`.

## Na później

- Automatyczne aktualizacje (wymagają podpisywania i miejsca na pliki), podpis instalatora, start z systemem.

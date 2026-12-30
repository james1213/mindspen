# Android — wersja 0.5

Kotlin 2.5, Jetpack Compose (Material 3), Room, WorkManager, OkHttp, kotlinx.serialization.
AGP 9.5, `minSdk` 26 (Android 8), `compileSdk` 37.1, Compose BOM 2026.12. Implementuje kontrakt z [`../api`](../api/README.md).

## Co działa

- **Logowanie** i **rejestracja z linkiem zaproszenia** (wystarczy wkleić cały link).
- **Lista notatek**: przypięte na górze, potem od ostatnio edytowanych; wyszukiwanie bez polskich znaków
  („zolty” znajduje „Żółty”); przeciągnięcie w dół = synchronizacja; przytrzymanie = przypnij / do kosza (z „Cofnij”).
- **Edytor blokowy**: Enter dzieli blok, Backspace na początku łączy z poprzednim, Enter w pustym punkcie
  listy kończy listę. Skróty: `- ` lista, `1. ` numerowana, `[] ` zadania, `# ` / `## ` / `### ` nagłówki, `> ` cytat.
  Trzy przyciski nad klawiaturą: lista zadań, lista, nagłówek. Formatowanie z innych urządzeń (pogrubienie itd.)
  jest wyświetlane i zachowywane przy edycji. Pusta, niezapisana notatka znika po wyjściu.
- **Szybki zapis** — jedno pole z klawiaturą od razu (~0,5 s), zapis do Skrzynki; wyjście też zapisuje:
  - długie przytrzymanie ikony → „Nowa notatka”,
  - kafelek **Szybka notatka** w szybkich ustawieniach (dodaj go przez edycję kafelków),
  - **Udostępnij → Szybka notatka** z dowolnej aplikacji (tekst, link).
- **Zdjęcia i pliki** (0.2): przycisk 📎 nad klawiaturą → **Zrób zdjęcie**, **Z galerii** (kilka naraz), **Plik**;
  **Udostępnij → Szybka notatka** ze zdjęciem albo plikiem (także kilkoma) z dowolnej aplikacji. Zdjęcia są
  zmniejszane do 2560 px (JPEG 85%, obrót z EXIF, bez danych EXIF, np. GPS; małe PNG/GIF/WebP bez zmian)
  i dostają miniaturę 512 px; limit 100 MB. W notatce miniatura (dotknięcie — pełny ekran z przybliżaniem),
  pliki otwierają się w innej aplikacji. Pliki z innych urządzeń: najpierw miniatura, oryginał przy otwarciu.
  Wysyłka zawsze przed rekordem załącznika; „Wysyłanie…” widać na miniaturze.
- **Notatniki** (0.3): menu z lewej (☰) — „Wszystkie notatki”, Skrzynka, własne notatniki, **Kosz**, „Nowy
  notatnik”; dla wybranego notatnika (⋮): „Udostępnij…”, „Zmień nazwę”, „Usuń notatnik” / „Opuść notatnik”.
  Te same opcje są przy każdym notatniku w menu z lewej (⋮), a „Usuń kilka notatników” usuwa wiele naraz (0.9.11).
  Nowa notatka („+”) powstaje w wybranym notatniku; szybki zapis zawsze do Skrzynki. **Przenoszenie** notatki:
  przycisk z nazwą notatnika u góry edytora, także do nowego notatnika („Nowy notatnik”, 0.9.16).
- **Wspólne notatniki rodzinne** (0.3): dodawanie osób po adresie e-mail, role „może edytować” / „tylko czyta”,
  zmiana roli, usunięcie dostępu, przekazanie notatnika. Notatki „tylko czyta” otwierają się bez możliwości zmian.
- **Udostępnianie jednej notatki** (0.9.15): ikona osób u góry edytora; zasady jak w przeglądarce (web/README.md). Odbiorca ma
  ją w „Wszystkie notatki” i w ☰ → „Udostępnione mi”, rezygnuje przez ikonę osób → „Usuń z moich notatek”. Gdy straci dostęp
  przy otwartej notatce, edytor się zamyka. Wymaga serwera 0.9.2.
- **Ikona udostępnienia** (0.9.15): przy wspólnych notatnikach (menu ☰, nazwa pod tytułem, przycisk w edytorze) i przy
  notatkach udostępnionych pojedynczo.
- **Zaproszenia z aplikacji** (0.3, administrator): menu → Zaproszenia — link do wysłania („Wyślij…”) albo
  skopiowania, lista, anulowanie.
- **Kosz** (0.3): przytrzymanie notatki → „Przywróć” / „Usuń na zawsze”, „Opróżnij kosz” (⋮); notatka z kosza
  otwiera się tylko do czytania; po 30 dniach znika sama (po synchronizacji).
- **Wygoda edytora** (0.5): po zaznaczeniu tekstu pasek nad klawiaturą zmienia się na **B / I / U / przekreślenie /
  zakreślenie / link**; kursor w linku — przycisk linku (edycja, otwarcie, usunięcie); **wcięcia list** (← →);
  **Cofnij / Ponów** na pasku; **przeciąganie bloków** za uchwyt ⋮⋮ po lewej (biblioteka `reorderable`).
- **Tytuł notatki** (0.4): osobne pole nad treścią (puste = pierwsza linijka jako podpowiedź; własny tytuł na liście
  i w wyszukiwaniu). Baza telefonu w wersji 3 (kolumna `notes.title`, automatyczna migracja).
- **Eksport i import notatek** (0.9.8): ☰ → Eksport notatek / Import notatek, w tych samych formatach co w wersji webowej:
  `.mindspen` (pełny zapis, opis: [`web/FORMAT.md`](../web/FORMAT.md)) i `.enex` (Evernote). Gotowe pliki trafiają do
  folderu Pobrane (na Androidzie 8–9 przez „Udostępnij”). Oryginały, których nie ma w telefonie, pobiera z serwera tylko
  na czas eksportu. Kod: `transfer/`; pliki czytane i pisane strumieniem.
- **Hasło** (0.9.13): ☰ → Zmień hasło; administrator w ☰ → Użytkownicy tworzy link do ustawienia nowego hasła i wysyła go
  („Wyślij…”) albo kopiuje. Link otwiera się w przeglądarce. Wymaga serwera 0.9.1.
- **Konta zakładane od ręki** (0.11.0, administrator): ☰ → Użytkownicy → Dodaj użytkownika — nazwa, e-mail i hasło (dwa razy),
  bez zaproszenia i poczty. Rejestracja z zaproszenia też wymaga powtórzenia hasła.
- **Poczta** (0.10.0, serwer 0.10.0 ze skonfigurowaną skrzynką): zaproszenie wysyłane na podany adres (☰ → Zaproszenia), kod
  z wiadomości przy zakładaniu konta z linku, który nie przyszedł mailem, i „Nie pamiętam hasła” na ekranie logowania (nowe
  hasło ustawia się w przeglądarce). Zasady: web/README.md.
- **Usunięcie wszystkiego** (0.9.12): ☰ → Usuń wszystkie notatki — na zawsze wszystkie własne notatki (także z kosza), notatniki
  i pliki, z serwera i ze wszystkich urządzeń, po wpisaniu hasła. Wymaga serwera 0.9.0 i połączenia z siecią.
- **Motywy**: ☰ → Motyw — zgodny z systemem (domyślnie, z kolorami z tapety na Androidzie 12+), jasny, ciemny, grafitowy (0.9.14),
  sepia, czarny (OLED); zapamiętany na telefonie, działa też w szybkim zapisie.
- **Nic nie ginie**: jeśli serwer odrzuci nową notatkę (np. brak uprawnień do notatnika), wraca ona
  jako nowa w Skrzynce; nowy blok odrzucony w cudzej notatce trafia do notatki „Odzyskane” w Skrzynce.
- **Synchronizacja offline**: wszystko zapisuje się najpierw w telefonie (Room), zmiany czekają w kolejce
  (outbox) i wysyłają się ~1 s po edycji, po odzyskaniu sieci i co godzinę w tle (WorkManager).
  Gdy aplikacja jest na ekranie, WebSocket przynosi zmiany z innych urządzeń w kilka sekund.
- **Zapis w trakcie pisania** (0.9.9): 0,4 s po ostatnim klawiszu, a przy pisaniu bez przerwy co najmniej co 2 s
  (`core/SaveDelay.kt`); od razu przy wyjściu z aplikacji. Szybki zapis trafia do Skrzynki przy każdym wyjściu z okna;
  po obrocie i wygaszeniu ekranu okno zostaje z wpisanym tekstem.
- **Bezpieczeństwo**: tokeny zaszyfrowane kluczem z Android Keystore; wersja produkcyjna łączy się tylko
  przez HTTPS.
- **Dane jednej osoby** (0.9.10): wylogowanie usuwa z telefonu wszystko, a nowa osoba zawsze zaczyna z pustą bazą
  (`data/UserData.kt`). Po wygaśnięciu sesji zostają tylko niewysłane zmiany: czekają na tę samą osobę, a gdy zaloguje się
  ktoś inny, są usuwane. Synchronizacja należy do sesji, w której się zaczęła — spóźniona odpowiedź serwera przepada.

## Uruchomienie

1. Uruchom serwer deweloperski (`server/`, patrz [server/README.md](../server/README.md)).
2. Otwórz katalog `android/` w Android Studio albo zbuduj z wiersza poleceń:

```powershell
./gradlew :app:installDebug
```

Na emulatorze komputer jest widoczny jako `10.0.2.2`, więc adres serwera to `http://10.0.2.2:8080`
(albo inny port, jeśli serwer działa np. na 18080 — adres można zmienić na ekranie logowania).
Wersja debug ma identyfikator `app.mindspen.android.debug` i pozwala na HTTP; wersja release — tylko HTTPS.

## Testy

```powershell
./gradlew :app:testDebugUnitTest
```

| Test | Co sprawdza |
|---|---|
| `FractionalIndexTest`, `IdsTest` | zgodność z wektorami z `api/fixtures` (te same co serwer) |
| `RecordsSerializationTest` | każdy rekord ze scenariuszy serwera odczytuje się i zapisuje bez utraty pól |
| `ClientSyncTest` (Robolectric) | scalanie zmian w outboxie, `text` i `marks` zawsze razem, nowa wersja bazowa po wysyłce, niewysłane zmiany na wierzchu po pobraniu, utrata dostępu, usunięcie członkostwa, ratowanie odrzuconych notatek i bloków (bez zapętlenia, gdy serwer odrzuca wszystko), wyszukiwanie bez polskich znaków; notatniki (rola, filtr, przeniesienie, usunięcie jako ostatni wpis kolejki, niewysłany znika lokalnie), kosz i opróżnianie po 30 dniach, rola „viewer”; pliki wysyłane przed rekordem załącznika, bez ponownej wysyłki, plik za duży nie blokuje synchronizacji, usuwanie zdjęcia z załącznikiem |
| `UserDataTest` (Robolectric) | nikt nie widzi cudzych notatek: zmiana osoby (także w trakcie synchronizacji), wygaśnięcie sesji i niewysłane zmiany, baza z wymieszanymi danymi ze starszej wersji |
| `SaveDelayTest` | kiedy zapisać pisany tekst (po przerwie, najpóźniej po 2 s) |
| `MarkOpsTest` | formatowanie zaznaczenia (włączanie, zdejmowanie, scalanie), linki |
| `TransferTest` (Robolectric) | eksport i import: wspólne przypadki z `api/fixtures/transfer` (telefon i web czytają nawzajem swoje pliki, taki sam odczyt i zapis treści Evernote), pomijanie notatek, które już są, brakujące i uszkodzone pliki, przerwanie. Nowe przykłady dla testu web: `-Pfixtures.update=true` |
| `AttachmentNamesTest` | nazwy plików załączników, adresowanie plików skrótem SHA-256 |
| `TextEditsTest` | przesuwanie formatowania przy pisaniu, podział bloku, skróty Markdown, link zaproszenia |

Przetestowane ręcznie na emulatorze (Android 16) z serwerem deweloperskim: logowanie, edytor i skróty
(także przy pisaniu z pełną prędkością adb — bez gubienia znaków), Backspace, wysyłka na serwer, notatka
z „innego urządzenia” pojawiająca się sama, wyszukiwanie, szybki zapis (skrót, kafelek, Udostępnij).
W 0.2: aktualizacja z 0.1.2 na emulatorze (migracja bazy 1 → 2, dane i sesja zostają), zdjęcie dodane w wersji
webowej widoczne w notatce, zdjęcie 4000×3000 z obrotem w EXIF dodane przez „Plik” → 1920×2560 z miniaturą,
podgląd na pełnym ekranie.
W 0.3: menu notatników, nowy notatnik i notatka w nim, przeniesienie, kosz z przywróceniem, okno udostępniania
(członkowie z serwera, zmiana roli), zaproszenie (utworzenie, anulowanie); rola administratora uzupełniana
z `/me` dla sesji sprzed aktualizacji.

## Budowa kodu

```
app.mindspen.android
├── core/      indeksy kolejności, identyfikatory, ujednolicanie tekstu do wyszukiwania, skróty, edycje tekstu
├── data/      rekordy (te same klasy = tabele Room = JSON z API), baza, LocalStore (zmiany + outbox), NotesRepository,
│              BlobStore (pliki w telefonie), AttachmentImporter (zdjęcia: zmniejszanie, obrót, miniatury)
├── sync/      SyncEngine (push/pull, nakładanie niewysłanych zmian), SyncScheduler + SyncWorker, SyncSocket
├── api/       ApiClient (REST, odświeżanie tokenów)
├── auth/      SessionStore (DataStore + Android Keystore)
├── capture/   QuickCaptureActivity, kafelek szybkich ustawień
└── ui/        ekrany Compose: logowanie, lista, edytor
```

Decyzje:

- **Modele pisane ręcznie** zamiast generowanych z `openapi.yaml` — rekordy są jednocześnie tabelami Room
  i formatem JSON, a zgodność z kontraktem pilnuje `RecordsSerializationTest` na scenariuszach serwera.
  Łatki są budowane jako `JsonObject`, bo muszą odróżniać „brak pola” od `null`.
- **Edytor trzyma stan pól lokalnie** i zapisuje do bazy w tle przez jedną kolejkę działającą w zasięgu
  aplikacji, więc pisanie nigdy nie czeka na bazę, a wyjście z ekranu w trakcie pisania niczego nie gubi.
- **Pola tekstowe na `TextFieldState`**: Enter, skróty Markdown i przesuwanie formatowania działają
  w `InputTransformation` — w tej samej transakcji co znak z klawiatury, więc szybkie pisanie nie gubi liter.
  Formatowanie rysuje `OutputTransformation` (`addStyle`).
- **Odczyt paczki outboxa i oznaczenie jej „w drodze” w jednej transakcji** (od 0.1.2) — wcześniej zmiana zapisana
  dokładnie w chwili rozpoczęcia wysyłki mogła dokleić się do wpisu już wysyłanego i zginąć (wykryte w wersji webowej).
- **Własny indeks wyszukiwania** (`search`, FTS4) z tekstem po ujednoliceniu — SQLite nie zamienia „ł” na „l”.
  Wpis to jedna linia, więc każde szukane słowo ma osobny warunek (słowa mogą być w różnych liniach notatki).

## Na później

- Widżet na ekranie głównym (Glance).
- Notatka głosowa.
- Wersja release: podpisywanie i ścieżka testów wewnętrznych w Google Play.

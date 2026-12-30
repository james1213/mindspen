# Web — wersja 0.5

Aplikacja webowa (PWA). Ten sam kod, zbudowany z `--mode desktop`, jest w aplikacji na Windows
([`desktop/`](../desktop/README.md)); różnice są w `src/platform.ts` i `src/ui/DesktopShell.tsx`.
TypeScript, React 19, Vite 8, Dexie (IndexedDB), `openapi-fetch` z typami wygenerowanymi z [`../api/openapi.yaml`](../api/openapi.yaml).
Implementuje kontrakt z [`../api`](../api/README.md) tak samo jak aplikacja na Androida.

## Co działa

- **Logowanie** i **rejestracja z linku zaproszenia** (`/register?invite=…` — link wygenerowany przez serwer prowadzi prosto tutaj).
- **Lista notatek**: przypięte na górze, potem od ostatnio edytowanych; wyszukiwanie po początkach słów
  bez polskich znaków („zolt row” znajduje „Żółty rower”).
- **Edytor blokowy** jak na Androidzie: Enter dzieli blok, Backspace na początku zamienia punkt listy w akapit,
  a potem łączy z poprzednim blokiem, Delete na końcu dołącza następny, Enter w pustym punkcie kończy listę.
  Skróty: `- ` lista, `1. ` numerowana, `[] ` zadania, `#`/`##`/`###` nagłówki, `> ` cytat.
  Na komputerze także: **Ctrl+B / Ctrl+I / Ctrl+U**, **Ctrl+Shift+X** (przekreślenie), **Tab / Shift+Tab** (wcięcie listy),
  strzałki góra/dół między blokami, wklejanie wielu linii jako wielu bloków (zawsze jako zwykły tekst).
  Formatowanie z innych urządzeń jest wyświetlane i zachowywane; kopie konfliktowe mają oznaczenie
  „Wersja z innego urządzenia”.
- **Szybki zapis**: przycisk „Nowa notatka” / „+” na telefonie, **Ctrl+Alt+N** z dowolnego miejsca;
  po zainstalowaniu (PWA) — skrót „Nowa notatka” na ikonie i **Udostępnij → Mind's Pen** na Androidzie.
  Pusta nowa notatka znika po wyjściu.
- **Zdjęcia i pliki** (0.2): przycisk 📎 na pasku, **wklejanie** (np. zrzut ekranu — Ctrl+V) i **przeciąganie** plików
  na notatkę. Zdjęcia są zmniejszane do 2560 px (JPEG 85%, bez danych EXIF, np. GPS; małe PNG/GIF/WebP bez zmian)
  i dostają miniaturę 512 px; limit 100 MB na plik. W notatce widać miniaturę (kliknięcie — pełny rozmiar
  i „Pobierz”), pliki mają kartę z nazwą i rozmiarem. Pliki z innych urządzeń: najpierw miniatura, oryginał dopiero
  przy otwarciu (api/README.md, rozdział 7). Dodane offline czekają w kolejce i wysyłają się **przed** rekordem
  załącznika; „Wysyłanie…” widać na miniaturze.
- **Notatniki** (0.3): wybór nad listą — „Wszystkie notatki”, Skrzynka, własne notatniki, **Kosz**; nowy notatnik,
  zmiana nazwy, usunięcie (notatki trafiają do Skrzynki). Nowa notatka powstaje w wybranym notatniku; „Udostępnij”
  i skrót z ikony zawsze do Skrzynki. W widoku wszystkich notatek przy notatce widać nazwę notatnika.
  **Przenoszenie** notatki: przycisk z nazwą notatnika nad notatką, także do nowego notatnika („Nowy notatnik…”, 0.9.16). Opcje każdego notatnika („⋯”: udostępnianie, nazwa,
  usunięcie) są też wprost na liście, a „Usuń kilka notatników…” usuwa wiele naraz (0.9.11); notatki trafiają do Skrzynki
  albo — po zaznaczeniu „Usuń też notatki” — do kosza.
- **Wspólne notatniki rodzinne** (0.3): „Udostępnij…” — dodanie osoby z kontem po adresie e-mail, role
  „może edytować” / „tylko czyta”, zmiana roli, usunięcie dostępu, przekazanie notatnika; członek może notatnik
  opuścić. Notatki z roli „tylko czyta” otwierają się bez możliwości zmian (z informacją na górze).
- **Udostępnianie jednej notatki** (0.9.15): ikona osób nad notatką — dodanie osoby po adresie e-mail, „może edytować” /
  „tylko czyta”, zmiana, odebranie dostępu; robi to właściciel notatnika, w którym jest notatka (także ze Skrzynki). Ta osoba
  widzi samą notatkę w „Wszystkie notatki” i w „Udostępnione mi” (pozycja pojawia się, gdy coś w niej jest), zmienia tylko
  treść i tytuł — bez przypinania, przenoszenia i kosza — i może z niej zrezygnować („Usuń z moich notatek”). Kosz właściciela
  ukrywa jej notatkę. Eksport idzie notatnikami, więc nie obejmuje cudzych pojedynczych notatek. Wymaga serwera 0.9.2.
- **Ikona udostępnienia** (0.9.15): przy wspólnych notatnikach (lista notatników, nazwa przy notatce) i przy notatkach
  udostępnionych pojedynczo; najechanie myszą mówi, komu albo przez kogo.
- **Zaproszenia z aplikacji** (0.3, administrator): menu konta → Zaproszenia — link do skopiowania, opcjonalnie
  tylko na wskazany adres, lista zaproszeń, anulowanie.
- **Kosz** (0.3): notatki od ostatnio usuniętych, otwierane tylko do czytania z „Przywróć” i „Usuń na zawsze”,
  „Opróżnij kosz”; po 30 dniach notatki znikają same.
- **Przypinanie**, „Cofnij” zaraz po przeniesieniu do kosza.
- **Wygoda edytora** (0.5): **Cofnij/Ponów** (Ctrl+Z, Ctrl+Y / Ctrl+Shift+Z, przyciski ↶ ↷ — pisanie łączy się
  w kroki co ok. sekundę; cofają się też Enter, łączenie bloków, typ, wcięcie, formatowanie, przeniesienie;
  historia obejmuje bieżące otwarcie notatki), **linki** (Ctrl+K albo 🔗 na zaznaczeniu; adres bez `https://`
  uzupełniany; edycja, otwarcie, usunięcie), **przeciąganie bloków** za uchwyt ⋮⋮ i **Alt+Shift+↑/↓**,
  przyciski wcięcia list (dla ekranów bez klawisza Tab).
- **Tytuł notatki** (0.4): osobne pole nad treścią. Puste = tytułem jest pierwsza linijka (widać ją jako szarą
  podpowiedź); wpisany — własny tytuł na liście i w wyszukiwaniu, a podgląd na liście zaczyna się od pierwszej
  linijki treści. Wyczyszczenie pola przywraca tytuł z pierwszej linijki. Enter / strzałka w dół — do treści.
- **Eksport i import notatek**: menu konta → Eksport notatek… / Import notatek…, w dwóch formatach:
  - `.mindspen` (0.9.7) — pełny zapis: bloki, przypięcia, notatniki, tagi, daty, oryginały i miniatury plików. Import
    odtwarza notatniki i domyślnie pomija notatki, które już tu są. Opis formatu: [`FORMAT.md`](FORMAT.md), kod: `src/native/`.
  - `.enex` (0.9.6) — do Evernote, jeden plik na notatnik, bez bloków i przypięć. Kod: `src/export/`, `src/import/`.
  Oryginały plików, których nie ma na urządzeniu, eksport pobiera z serwera.
- **Hasło** (0.9.13): menu konta → Zmień hasło… (kończy sesje na pozostałych urządzeniach). Zapomniane hasło: administrator
  w Użytkownicy… tworzy jednorazowy link, ważny 3 dni, i sam go przekazuje; strona `/reset` ustawia z niego nowe hasło bez
  starego i wylogowuje wszystkie urządzenia tej osoby. Token jest po „#”, więc nie trafia do logów. Wymaga serwera 0.9.1.
- **Konta zakładane od ręki** (0.11.0, administrator, serwer 0.11.0): menu konta → Użytkownicy… → Dodaj użytkownika — nazwa, e-mail
  i hasło (dwa razy). Bez zaproszenia i bez wysyłania poczty; adresu nikt nie sprawdza, a hasło przekazuje administrator.
  Rejestracja z zaproszenia też wymaga powtórzenia hasła.
- **Poczta** (0.10.0, wymaga serwera 0.10.0 ze skonfigurowaną skrzynką — `deploy/README.md`, rozdział 11): administrator wysyła
  zaproszenie na podany adres (link do skopiowania zostaje jako drugi sposób). Zakładając konto z linku, który nie przyszedł
  mailem, podaje się 6-cyfrowy kod wysłany na wpisany adres. „Nie pamiętam hasła” na ekranie logowania wysyła link do nowego
  hasła, ważny godzinę. Czy serwer wysyła pocztę, mówi `/health` (`mail`); bez niej ekrany wyglądają jak dotąd.
- **Usunięcie wszystkiego** (0.9.12): menu konta → Usuń wszystkie notatki… — na zawsze wszystkie własne notatki (także z kosza),
  notatniki, tagi i pliki, z serwera i ze wszystkich urządzeń, po wpisaniu hasła. Zostaje konto z pustą Skrzynką i notatniki
  udostępnione przez innych. Wymaga serwera 0.9.0 (`POST /me/erase`) i połączenia z siecią.
- **Skróty klawiszowe** (0.9.5): menu konta → Skróty klawiszowe… — lista wszystkich i zmiana każdego (kliknięcie i naciśnięcie
  nowych klawiszy), wyłączenie, powrót do domyślnych; zapamiętane na tym urządzeniu. Okno nie przyjmuje skrótów zajętych,
  potrzebnych do pisania ani takich, które na danej klawiaturze są literą (AltGr+N = „ń”). Lista i zasady:
  `src/core/shortcuts.ts`.
- **Motywy**: menu konta → Motyw… — zgodny z systemem (domyślnie), jasny, ciemny, grafitowy (0.9.14), sepia, czarny (OLED);
  zapamiętany w tej przeglądarce. Numer wersji aplikacji (i serwera) — w stopce listy i w menu konta.
- **Local-first i offline**: wszystko zapisuje się najpierw w przeglądarce (IndexedDB), zmiany czekają
  w kolejce (outbox) i wysyłają się ~1 s po edycji, po odzyskaniu sieci, po powrocie do karty i co 5 minut.
  WebSocket przynosi zmiany z innych urządzeń w kilka sekund. Service worker pozwala otworzyć aplikację bez sieci.
  Kilka kart naraz: synchronizacja i odświeżanie tokenu idą po kolei (Web Locks), zmiany widać we wszystkich kartach.
- **Zapis w trakcie pisania** (0.9.9): 0,4 s po ostatnim klawiszu, a przy pisaniu bez przerwy co najmniej co 2 s
  (`src/core/saveDelay.ts`). Przy schowaniu lub zamknięciu karty zapis rusza od razu, a niezapisany tekst trafia też do
  `localStorage` (`src/data/drafts.ts`) — jeśli karta nie zdąży zapisać go w bazie, wraca przy następnym otwarciu.
- **Bezpieczeństwo**: access token tylko w pamięci karty, refresh token w ciasteczku `HttpOnly` (nigdy w `localStorage`).
- **Dane jednej osoby** (0.9.10): każda osoba ma w przeglądarce osobną bazę (`mindspen-<id>`), a jedno wczytanie strony
  należy do jednej osoby — zalogowanie, wylogowanie, wygaśnięcie sesji i zmiana osoby w innej karcie wczytują stronę od nowa
  (`src/auth/session.ts`, `src/data/userData.ts`). Wylogowanie usuwa wszystko. Po wygaśnięciu sesji zostają tylko zmiany,
  których serwer jeszcze nie ma: czekają na tę samą osobę, a gdy zaloguje się ktoś inny, są usuwane.

## Uruchomienie (development)

1. Serwer deweloperski: `server/` → `./gradlew bootTestRun` (patrz [server/README.md](../server/README.md)).
2. W `web/`:

```powershell
npm install
```
```powershell
npm run dev
```

Aplikacja: http://localhost:5173 — zapytania `/api` (także WebSocket) Vite przekazuje do serwera na porcie 8080.
Inny port serwera (np. gdy 8080 jest zajęty):

```powershell
$env:MINDSPEN_API = "http://localhost:18080"; npm run dev
```

Wersja produkcyjna lokalnie (z service workerem): `npm run build`, potem `npm run preview` (port 4173).

## Testy i sprawdzanie

```powershell
npm test
```
```powershell
npm run typecheck
```

| Test | Co sprawdza |
|---|---|
| `core/core.test.ts` | `keyBetween` na wektorach z `api/fixtures` (te same co serwer i Android), UUIDv7, wyszukiwanie bez polskich znaków, skróty Markdown, przesuwanie/scalanie/przełączanie formatowania |
| `auth/switchUser.test.ts` | nikt nie widzi cudzych notatek: zmiana osoby w trakcie synchronizacji i z drugą kartą, wylogowanie bez sieci, wygaśnięcie sesji (niewysłane zmiany), ciasteczko innej osoby, przejście ze starej wspólnej bazy, aplikacja Windows |
| `data/drafts.test.ts` | zapis co 2 s przy pisaniu bez przerwy, kopia tekstu przy zamknięciu karty i jej odtworzenie, pomijanie nieaktualnej i uszkodzonej |
| `data/attachments.test.ts` | nazwy plików (rozszerzenie po przekodowaniu, limit 255 znaków) |
| `ui/editor/editorModel.test.ts` | Cofnij/Ponów (pisanie, podział i łączenie bloków, odtworzenie usuniętego bloku, czyszczenie Ponów), przenoszenie bloków (kolejność w bazie), linki |
| `sync/syncEngine.test.ts` | notatniki (rola, wysyłka bez `ownerId`, filtr listy, przeniesienie, usunięcie: najpierw przeniesienia, usunięcie jako ostatni wpis, notatnik niewysłany znika lokalnie), kosz (kolejność, trwałe usunięcie, opróżnianie po 30 dniach, cudze notatki zostają), rola „viewer”; pliki wysyłane przed rekordem załącznika, bez ponownej wysyłki pliku, który serwer ma, plik odrzucony jako za duży nie blokuje synchronizacji, usuwanie zdjęcia z załącznikiem; outbox (kolejność, scalanie, `text` + `marks` razem), zmiany pisane w trakcie wysyłki, niewysłane zmiany na wierzchu po pobraniu, ratowanie odrzuconych notatek i bloków (bez zapętlenia), utrata dostępu, usunięte członkostwo, `410`, wyszukiwanie, znikanie pustej notatki |

Przetestowane ręcznie w Chrome z serwerem deweloperskim: logowanie i rejestracja z zaproszenia, szybkie pisanie
ze skrótami i pogrubieniem (wszystko trafia na serwer), zmiana „z innego urządzenia” pojawiająca się sama,
Backspace/łączenie bloków, wyszukiwanie, kosz z „Cofnij”, widok telefonu, `/new?text=…` (Udostępnij),
wersja produkcyjna z nagłówkiem Content-Security-Policy z nginx (bez błędów), wylogowanie.
W 0.2: zdjęcie 3000×2000 zmniejszone do 2560×1707 z miniaturą, plik PDF, wysyłka na serwer, pobranie
po wyczyszczeniu pamięci (najpierw tylko miniatura, oryginał po otwarciu podglądu), usuwanie, zdjęcie z Androida.
W 0.3: nowy notatnik, notatka w nim, przeniesienie, udostępnienie (adres bez konta — czytelny komunikat; konto
testowe — dodane), zmiana roli na „tylko czyta” i ta sama notatka u drugiej osoby bez możliwości edycji,
zaproszenie (utworzenie, anulowanie), kosz z przywróceniem.

Po zmianie `api/openapi.yaml`: `npm run gen:api` (typy w `src/api/schema.d.ts`).

## Budowa kodu

```
src/
├── core/       indeksy kolejności, UUIDv7, ujednolicanie tekstu, skróty Markdown, formatowanie, SHA-256, zdjęcia
├── data/       rekordy, baza IndexedDB (Dexie), LocalStore (zmiany + outbox), NotesRepo, attachments (import plików)
├── sync/       SyncEngine (push/pull), SyncScheduler (kiedy synchronizować), SyncSocket (WebSocket)
├── api/        klient REST z typami z openapi.yaml, tokeny i ich odświeżanie, family.ts (udostępnianie, zaproszenia)
├── auth/       sesja (logowanie, rejestracja, wylogowanie, praca offline)
├── ui/         ekrany: logowanie, rejestracja, lista z notatnikami, edytor (editor/), okna (FamilyDialogs, Modal)
└── container.ts  połączenie części (odpowiednik AppContainer.kt)
```

Decyzje:

- **Rekordy jako zwykłe obiekty JSON** — łatki naturalnie odróżniają „brak pola” od `null`; typy z `openapi.yaml`
  tylko dla REST.
- **Każdy blok to osobny `contenteditable`**, którego zawartość rysujemy sami z (tekst, formatowanie) — przeglądarka
  nie wstawia własnego HTML, a pozycje liczymy w jednostkach UTF-16 jak w kontrakcie. Enter, Backspace, wklejanie
  i formatowanie przechwytujemy (`keydown` + `beforeinput` dla klawiatur ekranowych); w trakcie składania znaków
  przez IME (np. klawiatura telefonu) nie ruszamy DOM.
- **Edytor trzyma stan lokalnie** i zapisuje do bazy w tle przez jedną kolejkę, więc pisanie nigdy nie czeka na bazę.
- **Usunięcie notatnika jako osobny, ostatni wpis w kolejce** — serwer odrzuca usunięcie niepustego notatnika,
  więc najpierw idą przeniesienia notatek (zwykłe scalanie zmian mogłoby postawić usunięcie przed nimi).
- **Odczyt paczki outboxa i oznaczenie jej „w drodze” w jednej transakcji** — bez tego zmiana wpisana dokładnie
  w chwili rozpoczęcia wysyłki doklejała się do wpisu już wysyłanego i ginęła (wykryte przy szybkim pisaniu).
- Bez `React.StrictMode`: podwójne montowanie w trybie deweloperskim skasowałoby nową notatkę jako „pustą”.

## Na później

- Podpisy pod zdjęciami, „Udostępnij” zdjęć do zainstalowanej PWA, czyszczenie starych plików z pamięci przeglądarki.
- Zaznaczanie wielu bloków naraz, tagi.
- Automatyczne aktualizacje aplikacji na Windows.

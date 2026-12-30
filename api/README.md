# Kontrakt API — wersja 0.1

Ten katalog jest **jedynym źródłem prawdy** dla serwera (Java), aplikacji na Androida (Kotlin)
i aplikacji webowej/Windows (TypeScript). Jeśli implementacja i ten dokument się różnią —
błąd jest w implementacji albo trzeba najpierw zmienić kontrakt.

| Plik | Co zawiera |
|---|---|
| [`openapi.yaml`](openapi.yaml) | Wszystkie endpointy HTTP i struktury danych |
| [`fixtures/`](fixtures/) | Wspólne przypadki testowe w JSON — uruchamiane przez testy w Javie, Kotlinie i TypeScripcie |
| [`tools/`](tools/) | Implementacja referencyjna (Node.js, bez zależności), która generuje i sprawdza `fixtures/`, oraz `check-contract.py` — spójność `openapi.yaml` i przypadków testowych |

Generowanie kodu z `openapi.yaml`:

- **Serwer:** bez generowania — rekordy synchronizacji są obsługiwane jako JSON (pola encji w `jsonb`), a pozostałe
  DTO napisane ręcznie. Zgodność pilnują testy na `fixtures/` (patrz [`server/README.md`](../server/README.md)).
- **Android:** bez generowania — rekordy są jednocześnie tabelami Room i formatem JSON (kotlinx.serialization);
  zgodność pilnuje test odczytu wszystkich rekordów z `fixtures/` (patrz [`android/README.md`](../android/README.md)).
- **Web/Windows:** `openapi-typescript` + `openapi-fetch`.

> **Ważne przy łatkach (patch):** pole *nieobecne* oznacza „bez zmian”, a pole z wartością `null`
> oznacza „ustaw null”. Serwer czyta łatki jako drzewo JSON, więc rozróżnia te przypadki bez dodatkowych typów.
> W Kotlinie wygenerowane klasy tego nie rozróżniają, więc łatki budujemy jako `JsonObject`
> (`buildJsonObject { … }` z kotlinx.serialization) — w outboxie i tak są przechowywane jako JSON.

---

## 1. Zasady ogólne

1. **Local-first.** Klient zapisuje każdą zmianę najpierw w lokalnej bazie SQLite i w lokalnej
   kolejce wychodzącej (*outbox*). Synchronizacja odbywa się w tle; interfejs nigdy nie czeka na serwer.
2. **Serwer nie interpretuje treści notatek.** Przechowuje, sprawdza uprawnienia i scala wersje,
   ale wyszukiwanie odbywa się na urządzeniach. Dzięki temu w przyszłości można dodać szyfrowanie end-to-end.
3. **Nic nie ginie.** Każda reguła rozstrzygania konfliktów jest tak dobrana, żeby nie stracić
   tekstu wpisanego przez człowieka. W razie wątpliwości powstaje kopia, a nie nadpisanie.
4. Wszystkie ścieżki mają prefiks **`/api/v1`**. Czas zawsze w UTC, format ISO 8601.

## 2. Identyfikatory

- Identyfikatory rekordów tworzy **klient**, jako **UUIDv7** (zawierają czas, więc dobrze się indeksują).
  Dzięki temu notatkę można utworzyć offline.
- Niektóre identyfikatory są **wyliczane deterministycznie** jako UUIDv3 = MD5 z bajtów UTF-8 nazwy,
  bez przestrzeni nazw — dokładnie tak, jak robi to Java `UUID.nameUUIDFromBytes(name.getBytes(UTF_8))`:

  | Do czego | Nazwa |
  |---|---|
  | Kopia konfliktowa bloku | `conflict-copy:<opId>` |
  | Powiązanie notatka–tag | `note-tag:<noteId>:<tagId>` |
  | Członkostwo w notatniku (tworzy serwer) | `notebook-member:<notebookId>:<userId>` |
  | Dostęp do pojedynczej notatki (tworzy serwer) | `note-member:<noteId>:<userId>` |

  UUID w nazwach zapisujemy małymi literami. Wektory testowe: [`fixtures/derived-ids.json`](fixtures/derived-ids.json).
  Dzięki temu dwa urządzenia, które offline otagują tę samą notatkę tym samym tagiem, utworzą
  **ten sam** rekord, a nie duplikat.

## 3. Encje

Każdy synchronizowany rekord ma wspólne pola meta:

| Pole | Kto ustawia | Znaczenie |
|---|---|---|
| `id` | klient | UUID |
| `entity` | — | rodzaj rekordu (dyskryminator) |
| `version` | serwer | numer wersji rekordu: 1 po utworzeniu, +1 przy każdej zmianie |
| `seq` | serwer | pozycja w globalnym dzienniku zmian (kursor synchronizacji) |
| `createdAt` | klient (przy tworzeniu) | kiedy rekord powstał na urządzeniu; gdy brak — czas serwera; potem niezmienne |
| `createdBy`, `updatedBy` | serwer | użytkownik |
| `updatedAt` | serwer | czas ostatniej zmiany na serwerze |
| `deleted` | klient/serwer | znacznik usunięcia (*tombstone*) |

| Encja | Najważniejsze pola | Uwagi |
|---|---|---|
| `notebook` | `kind` (`inbox`/`regular`), `name`, `icon`, `ownerId` | Każdy użytkownik ma dokładnie jedną **Skrzynkę** (`inbox`), tworzoną przez serwer przy rejestracji; nie da się jej usunąć ani udostępnić |
| `notebookMember` | `notebookId`, `userId`, `role`, `displayName` | Tylko do odczytu przez synchronizację; zmienia się przez `/notebooks/{id}/members` |
| `note` | `notebookId`, `title`, `pinned`, `trashedAt`, `editedAt` | `title` = tytuł nadany przez użytkownika (do 200 znaków); `null` = tytułem jest pierwsza niepusta linijka notatki (tak jest domyślnie) |
| `block` | `noteId`, `position`, `type`, `text`, `marks`, `level`, `indent`, `checked`, `language`, `attachmentId`, `conflictOf`, `groupId`, `contentVersion` | Patrz rozdział 4 |
| `tag` | `ownerId`, `name` | Tagi są **prywatne** dla użytkownika |
| `noteTag` | `ownerId`, `noteId`, `tagId` | Id wyliczane (rozdział 2) |
| `attachment` | `noteId`, `sha256`, `mimeType`, `fileName`, `size`, `width`, `height`, `thumbnailSha256` | Metadane pliku; same bajty — rozdział 7 |

Pola **niezmienne** po utworzeniu (próba zmiany → odrzucenie `immutable_field`):
`createdAt` we wszystkich encjach, `block.noteId`, `noteTag.noteId`, `noteTag.tagId`
oraz wszystkie pola `attachment` poza `deleted`.

Kolejność na listach:
- notatki: najpierw przypięte, potem malejąco po `editedAt`;
- bloki w notatce: rosnąco po `(position, id)`;
- notatniki: Skrzynka pierwsza, potem alfabetycznie.

**Kosz:** `note.trashedAt != null` oznacza notatkę w koszu; przywrócenie = `trashedAt: null`.
Trwałe usunięcie (`deleted: true`) jest dozwolone tylko dla notatek w koszu. Łatka może zrobić obie rzeczy naraz
(`trashedAt` i `deleted: true`, np. zmiany scalone w kolejce przed wysłaniem), o ile nie jest nieaktualna.
Klient usuwa z kosza notatki starsze niż 30 dni.

**Usuwanie kaskadowe:** trwałe usunięcie notatki usuwa też jej bloki, załączniki i powiązania z tagami;
usunięcie tagu usuwa jego powiązania; usunięcie notatnika usuwa członkostwa. Notatnik można usunąć tylko, gdy nie ma w nim notatek
(klient najpierw je przenosi lub usuwa). Skrzynki nie da się usunąć.

**Usunięcie wszystkiego** (`POST /me/erase` z hasłem): serwer w jednej transakcji usuwa na zawsze notatki (także z kosza)
i załączniki ze wszystkich notatników, których użytkownik jest właścicielem, same te notatniki i tagi. Zostają konto, pusta
Skrzynka i notatniki udostępnione przez innych. Tombstones nie mają już treści (`text`, `title`, nazwy). Klient, który o to
poprosił, czyści swoją bazę razem z niewysłanymi zmianami i pobiera stan od zera; pozostałe urządzenia usuwają dane przy
zwykłej synchronizacji, a zmiany, których wcześniej nie wysłały, trafiają do Skrzynki jak przy każdym usuniętym notatniku.

## 4. Bloki

Notatka to uporządkowana lista bloków.

| `type` | Dodatkowe pola |
|---|---|
| `paragraph` | — |
| `heading` | `level`: 1–3 |
| `bullet` | `indent`: 0–6 |
| `numbered` | `indent`: 0–6 (numeracja liczona przez klienta) |
| `checkbox` | `indent`: 0–6, `checked` |
| `quote` | — |
| `code` | `language` (opcjonalnie) |
| `divider` | — (`text` pusty) |
| `image` | `attachmentId`; `text` = podpis |
| `file` | `attachmentId`; `text` = podpis |

Każdy blok może mieć `groupId` (uuid albo null). Sąsiednie bloki z tym samym `groupId` tworzą grupę — w interfejsie
to „blok” tekstu, który użytkownik zaznaczył i przesuwa w całości; pozostałe linie notatki to zwykły ciągły tekst.
Klient nadaje nowy `groupId` przy tworzeniu grupy, a nowe linie dopisane wewnątrz grupy dziedziczą go.

### Formatowanie w tekście (`marks`)

```json
{ "type": "bold", "start": 0, "end": 5 }
{ "type": "link", "start": 6, "end": 12, "href": "https://example.com" }
```

- Typy: `bold`, `italic`, `underline`, `strike`, `code`, `highlight`, `link` (`href` wymagany tylko dla `link`)
  oraz formatowanie z wartością `value` (wymagana dla tych typów, zabroniona dla pozostałych):
  - `color` — kolor tekstu: `red`, `orange`, `yellow`, `green`, `blue`, `purple`, `gray` (nazwy, nie kody — każda
    aplikacja dobiera odcień do jasnego/ciemnego motywu),
  - `font` — rodzaj czcionki: `serif`, `mono` (stała szerokość), `hand` (odręczna); brak = czcionka domyślna,
  - `size` — rozmiar: `small`, `large`, `huge`; brak = normalny.
  Na jednym fragmencie może być najwyżej jeden kolor, jedna czcionka i jeden rozmiar.
- `start`/`end` to indeksy w **jednostkach UTF-16**, zakres `[start, end)`. `String` w Javie i Kotlinie
  oraz JavaScript liczą dokładnie tak samo, więc indeksy są przenośne bez konwersji.
- **Normalizacja** (klient robi ją przed zapisem): brak pustych zakresów; zakresy tego samego typu
  (i tego samego `href` / `value`) nie nachodzą na siebie ani nie stykają — są scalane; lista posortowana po
  `(start, end, type)`.
- **`text` i `marks` zawsze wysyłane razem**, jeśli zmieniło się którekolwiek z nich.

### Kolejność (`position`)

- `position` to **indeks ułamkowy** (*fractional index*): ciąg znaków `0-9A-Za-z`, porównywany
  **bajt po bajcie**. Wstawienie bloku między dwa inne nie wymaga zmiany pozostałych.
- Algorytm: `keyBetween(a, b)` (wariant „fractional-indexing” z częścią całkowitą, alfabet base62).
  Implementacja referencyjna: [`tools/fractional-index.mjs`](tools/fractional-index.mjs),
  wektory testowe: [`fixtures/fractional-index.json`](fixtures/fractional-index.json).
- Dwa urządzenia mogą offline wygenerować ten sam klucz — remis rozstrzyga `id`.
- **PostgreSQL:** kolumna `position` musi mieć `COLLATE "C"`, inaczej sortowanie będzie błędne.
  SQLite (domyślne `BINARY`), `String.compareTo` w Javie/Kotlinie i JavaScript `<` są zgodne.

### Wersja treści (`contentVersion`)

Serwer pamięta dla bloku `contentVersion` — numer wersji, w której ostatnio zmieniła się **treść**
(`text` lub `marks`). Dzięki temu odróżnia prawdziwy konflikt treści od niegroźnych równoległych
zmian (np. jedna osoba odhacza pozycję listy, druga poprawia jej tekst).

## 5. Uprawnienia

Uprawnienia są nadawane **na poziomie notatnika**, a dodatkowo można udostępnić **pojedynczą notatkę** (niżej):

| Rola | Może |
|---|---|
| `owner` | wszystko, w tym zmiana nazwy, usunięcie notatnika i zarządzanie członkami |
| `editor` | tworzyć i zmieniać notatki, bloki i załączniki w notatniku |
| `viewer` | tylko czytać |

- Notatka, jej bloki i załączniki dziedziczą uprawnienia notatnika.
- Przeniesienie notatki do innego notatnika wymaga roli `editor` lub `owner` w **obu** notatnikach.
- Tagi i `noteTag` widzi i zmienia tylko ich właściciel (`ownerId`). Można tagować każdą notatkę,
  którą się widzi — także jako `viewer`.
- Utworzenie notatnika (`notebook`) robi z autora jego właściciela (serwer tworzy rekord `notebookMember`).
- Członków dodaje i zmienia tylko właściciel (`/notebooks/{id}/members`, role `editor`/`viewer`). Członek może sam
  opuścić notatnik; właściciel nie może. Ponowne dodanie usuniętej osoby przywraca ten sam rekord członkostwa.
- Właściciel może **przekazać notatnik** innemu członkowi (`PATCH …/members/{userId}` z rolą `owner`): ta osoba
  zostaje właścicielem, dotychczasowy właściciel — edytorem, a `notebook.ownerId` się zmienia.
- Rejestracja jest **tylko na zaproszenie** administratora: wysłane przez serwer mailem albo jako link do przekazania.
  Administrator może też sam założyć konto (`POST /users`).

**Pojedyncza notatka** (`/notes/{id}/members`, rekordy `noteMember`): właściciel notatnika — także Skrzynki, której samej
udostępnić się nie da — daje dostęp do jednej notatki, z jej liniami i załącznikami.

- `viewer` czyta. `editor` zmienia też linie, załączniki i tytuł, ale nie może notatki przenieść, przypiąć, wyrzucić do kosza
  ani usunąć: w łatce notatki wolno mu wysłać tylko `title` i `editedAt` (inne pola → `rejected/forbidden`).
- Osoba z dostępem nie widzi notatnika, w którym notatka leży. Klient pokazuje ją w „Wszystkich notatkach” i „Udostępnionych mi”;
  notatki w koszu właściciela nie pokazuje wcale.
- Dostęp jest przypisany do notatki: przeniesienie jej do innego notatnika niczego nie zmienia. Trwałe usunięcie notatki usuwa też dostęp.
- Osoba może sama zrezygnować z notatki. Gdy ma dostęp i do notatnika, i do notatki, liczy się szerszy.

## 6. Synchronizacja

### 6.1 Wysyłanie zmian — `POST /sync/push`

Klient wysyła listę zmian (maks. 500), przetwarzanych **po kolei**:

```json
{
  "opId": "0193a7c2-…",
  "entity": "block",
  "id": "0193a7c1-…",
  "baseVersion": 4,
  "patch": { "text": "Kupić zimne mleko", "marks": [] }
}
```

- `opId` — unikalny identyfikator operacji (UUIDv7). Ponowne wysłanie tego samego `opId`
  (np. po zerwanym połączeniu) zwraca **ten sam wynik** i niczego nie zmienia drugi raz.
- `baseVersion` — wersja rekordu, którą klient znał, robiąc zmianę; `0` = tworzenie nowego rekordu.
- `patch` — tylko zmienione pola. Usunięcie: `{ "deleted": true }`.
- Rekordy nadrzędne muszą być w tej samej lub wcześniejszej paczce przed podrzędnymi
  (notatka przed jej blokami).

Wynik każdej zmiany: `applied`, `conflict` albo `rejected` (+ `reason`), aktualny stan rekordu
z serwera (`record`), a przy konflikcie dodatkowo kopia konfliktowa (`conflictCopy`). Pola bez wartości
są pomijane (np. `record` przy odrzuceniu rekordu, którego użytkownik nie może czytać).

#### Reguły rozstrzygania (w tej kolejności)

Oznaczenia: `R` — rekord na serwerze, `P` — łatka, *nieaktualna* = `baseVersion < R.version`,
*zmienia treść* = łatka zawiera `text`/`marks` różne od `R`.

| # | Sytuacja | Wynik |
|---|---|---|
| 1 | `opId` już przetworzony | ten sam wynik co poprzednio |
| 2 | Rekord nie istnieje, `baseVersion = 0` | utworzenie (`version = 1`) → `applied`; brak uprawnień → `rejected/forbidden`; brak rodzica → `parent_not_found`; rodzic usunięty → `parent_deleted` |
| 3 | Rekord nie istnieje, `baseVersion > 0` | `rejected/not_found` |
| 4 | Brak uprawnień do zapisu | `rejected/forbidden` (rekord zwracany tylko, jeśli użytkownik może go czytać); notatka rodzica trwale usunięta → `parent_deleted` |
| 5 | `baseVersion > R.version` | `rejected/invalid_base_version` |
| 6 | Łatka zmienia pole niezmienne | `rejected/immutable_field` |
| 7 | Usunięcie, a `R` już usunięty | `applied` bez zmian |
| 8 | Usunięcie nieaktualne, a treść `R` zmieniła się po `baseVersion` | `rejected/modified_since_base` — **nie kasujemy tekstu, którego autor usunięcia nie widział** |
| 9 | Usunięcie (pozostałe przypadki) | `applied` |
| 10 | `R` usunięty, łatka zmienia treść | **przywrócenie** bloku z nową treścią → `applied` |
| 11 | `R` usunięty, łatka nie zmienia treści | `rejected/deleted` |
| 12 | Łatka nieaktualna, zmienia treść, a treść `R` też zmieniła się po `baseVersion` | **konflikt**: pola nietreściowe z łatki trafiają do `R`, a treść klienta do **nowego bloku — kopii konfliktowej** wstawionej zaraz za `R` (`conflictOf = R.id`, id wyliczane z `opId`) → `conflict` |
| 13 | Pozostałe przypadki | pola z łatki nadpisują `R` (*ostatni zapis wygrywa*) → `applied`; jeśli żadne pole się nie zmieniło — bez nowej wersji |

Przed regułą 2 serwer odrzuca łatkę z polem spoza schematu `*Patch` (np. `kind`, `ownerId`,
`contentVersion`) albo z niepoprawną wartością → `rejected/validation_failed`.

**Przeniesienie notatki do innego notatnika:** jej bloki i załączniki dostają nowy `seq` (bez zmiany
wersji), żeby członkowie nowego notatnika je pobrali. Członkowie starego notatnika, którzy nie należą
do nowego, dostają notatkę i jej bloki/załączniki na liście `revoked` (rozdział 6.2).

Kopia konfliktowa jest zwykłym blokiem; klient wyświetla ją z oznaczeniem „Wersja z innego urządzenia”.
Użytkownik łączy teksty i usuwa kopię albo czyści `conflictOf`.

### 6.2 Pobieranie zmian — `GET /sync/changes?cursor=N`

- Zwraca rekordy widoczne dla użytkownika, zmienione po kursorze `N` (`seq > N`), posortowane po `seq`,
  w paczkach (`limit` domyślnie 500, maks. 1000), oraz nowy `cursor` i `hasMore`. Z `countRemaining=true`
  także `remaining` — ile zmian zostało po tej paczce (do paska postępu).
- Rekordy są w **pełnym, aktualnym stanie** — klient robi po prostu *upsert*.
- Lista `revoked` zawiera rekordy, do których użytkownik **stracił dostęp** — klient usuwa je lokalnie
  (bez wysyłania czegokolwiek na serwer). `cursor` obejmuje zarówno `records`, jak i `revoked`.
- Użytkownik zawsze dostaje **własne** rekordy `notebookMember`, także usunięte. Gdy pojawi się
  nowe członkostwo — klient pobiera zaległe dane notatnika: `GET /sync/changes?cursor=0&notebookId=X`.
  Gdy członkostwo zniknie (`deleted: true`) — klient kasuje lokalnie cały notatnik.
- **Udostępnione notatki** dostaje tylko klient, który wysyła `noteSharing=true` (starsze wersje nie znają rekordów
  `noteMember`). Nadanie dostępu daje notatce, jej liniom i załącznikom nowy `seq` bez nowej wersji, więc przychodzą w zwykłym
  pobieraniu. Tak samo dzieje się z zaległymi udostępnieniami przy pierwszym żądaniu urządzenia z tym parametrem i po
  usunięciu z notatnika osoby, która ma osobny dostęp do którejś z jego notatek. Własny `noteMember` z `deleted: true` —
  klient usuwa notatkę u siebie, chyba że widzi ją przez notatnik.
- Serwer trzyma *tombstones* przez 90 dni. Kursor starszy niż najstarszy zachowany wpis → **`410 Gone`**:
  klient czyści lokalną bazę (zachowując niewysłane zmiany) i synchronizuje od `cursor=0`. Tak samo dzieje się po
  przywróceniu serwera z kopii zapasowej (`deploy/after-restore.sql`).
  Granicą jest `purged_seq` — najwyższy `seq` usuniętych już wpisów **wszystkich** użytkowników — dlatego:
  - Ostatnia paczka (`hasMore: false`) zwraca `cursor` nie niższy niż `purged_seq`, nawet jeśli ostatni rekord widoczny
    dla użytkownika ma niższy `seq`. Klient ma już wtedy wszystko, a przyszłe zmiany dostaną wyższy `seq`.
    `cursor` nie musi więc odpowiadać żadnemu rekordowi — klient tylko go zapamiętuje i odsyła.
  - W trakcie pobierania od `cursor=0` w paczkach kursory pośrednie mogą być niższe niż `purged_seq`. Serwer pamięta
    w sesji urządzenia, przy jakim `purged_seq` pobieranie się zaczęło, i przyjmuje je, dopóki ta wartość się nie zmieni.
    Jeśli w międzyczasie serwer usunie kolejne wpisy (albo urządzenie zaloguje się ponownie), klient dostaje `410`
    i zaczyna od nowa.
  - Pobieranie jednego notatnika (`notebookId`) nigdy nie zwraca `410`: zawsze zaczyna się od zera, a usunięcia
    w jego trakcie klient dostaje w zwykłym pobieraniu.

### 6.3 Reguły po stronie klienta

1. **Outbox.** Każda lokalna zmiana trafia do kolejki z `baseVersion` = ostatnia znana wersja z serwera.
   Niewysłane wpisy dla tego samego rekordu są **scalane** (łączone łatki, ten sam `baseVersion`).
   Wpisu wysłanego choć raz nie wolno już zmieniać — także po błędzie sieci, bo nie wiadomo, czy serwer go zapisał.
   Klient wysyła go ponownie bez zmian (ten sam `opId`), a dalsze edycje trafiają do nowego wpisu.
   Dwa wpisy tego samego rekordu **nie mogą iść w jednej paczce**: drugi zna swoją wersję bazową dopiero
   z odpowiedzi na pierwszy, więc serwer uznałby go za konflikt.
2. **Po odpowiedzi na push:** lokalny rekord = `record` z serwera, na to nakładamy pozostałe
   niewysłane łatki tego rekordu i ustawiamy im `baseVersion = record.version`.
   Kopię konfliktową (`conflictCopy`) zapisujemy jak każdy inny rekord; niewysłany jeszcze tekst tego bloku
   przenosimy do kopii (to dalszy ciąg wersji użytkownika), żeby nie nadpisał cudzego.
   `rejected` → odrzucamy lokalną zmianę i bierzemy stan serwera.
3. **Po pobraniu (pull):** *upsert* rekordu; jeśli w outboxie są niewysłane łatki tego rekordu —
   nakładamy je na nowy stan, ale **nie zmieniamy** ich `baseVersion` (serwer musi wiedzieć, że zmiana
   powstała na starszej wersji).
4. **Kiedy synchronizować:** zaraz po zmianie (z opóźnieniem ~1 s, żeby zebrać szybkie pisanie),
   po odzyskaniu sieci, przy starcie aplikacji i po powiadomieniu przez WebSocket.
   Na Androidzie przez `WorkManager` (działa także po zamknięciu aplikacji).
5. Edycja bloku aktualizuje też `note.editedAt` (osobna łatka notatki, scalana w outboxie).
6. **Odrzucone tworzenie nie kasuje tekstu.** Nowa notatka odrzucona z powodu `forbidden`, `parent_not_found`
   albo `parent_deleted` jest tworzona ponownie w Skrzynce (bloki razem z nią). Nowy blok odrzucony w notatce,
   której nie da się przenieść, trafia do nowej notatki „Odzyskane” w Skrzynce.

### 6.4 Powiadomienia na żywo — WebSocket `GET /api/v1/sync/ws`

Kanał służy **wyłącznie do powiadomień**; dane zawsze idą przez `/sync/changes`.

```
klient → {"type":"auth","accessToken":"…"}        (pierwsza wiadomość, max 5 s po połączeniu)
serwer → {"type":"ready"}
serwer → {"type":"changed","cursor":1234}         (pojawiły się zmiany widoczne dla użytkownika)
klient → {"type":"ping"}   serwer → {"type":"pong"}   (co 30 s)
```

Token nie jest przesyłany w adresie URL, żeby nie trafiał do logów. Zły token, brak uwierzytelnienia w ciągu 5 s
albo zakończenie sesji → serwer zamyka połączenie kodem **4401**; klient odświeża token i łączy się ponownie
(z rosnącym opóźnieniem). Po `ready` klient robi zwykły pull — powiadomienia dotyczą tylko zmian po połączeniu.

## 7. Załączniki i obrazy

1. Klient liczy **SHA-256** pliku i robi `HEAD /blobs/{sha256}`. Jeśli plik już jest — nie wysyła go ponownie.
2. Inaczej `PUT /blobs/{sha256}` z bajtami pliku; serwer sprawdza zgodność skrótu.
3. Obrazy klient zmniejsza przed wysłaniem (dłuższy bok maks. 2560 px, JPEG/WebP ~85%)
   i tworzy **miniaturę** (dłuższy bok 512 px) — wysyłaną jako osobny blob (`thumbnailSha256`).
4. Rekord `attachment` idzie zwykłą synchronizacją. Inne urządzenia pobierają najpierw miniaturę,
   a oryginał dopiero przy otwarciu.
5. `HEAD`/`GET /blobs/{sha256}` są dostępne dla osoby, która wysłała plik, oraz dla każdego, kto widzi żywy
   załącznik z tym skrótem (jako plik albo miniaturę). Odpowiedź ma `Cache-Control: private, max-age=31536000, immutable`.
   Pobranie wymaga nagłówka `Authorization`, więc web pobiera obrazy przez `fetch` i wyświetla je przez `URL.createObjectURL`.
6. Limit rozmiaru jednego pliku: 100 MB (konfigurowalny) → `413`.
7. Blob, do którego nie odwołuje się żaden załącznik, serwer usuwa po 7 dniach.

## 8. Logowanie

- `POST /auth/login` → **access token** (JWT, ważny 15 min) + **refresh token** (ważny 90 dni,
  jednorazowy — każde odświeżenie wydaje nowy). Każde logowanie to osobna **sesja urządzenia**,
  którą można zdalnie zakończyć (`DELETE /auth/sessions/{id}`).
- **Android / Windows:** refresh token w odpowiedzi JSON, przechowywany w bezpiecznym magazynie systemu
  (Android Keystore / Windows Credential Manager).
- **Web:** refresh token tylko w ciasteczku `HttpOnly; Secure; SameSite=Strict; Path=/api/v1/auth`,
  nigdy w JSON ani `localStorage`.
- **Dane na urządzeniu należą do jednej osoby.** Klient usuwa je po wylogowaniu i po zakończeniu sesji (`401` z odświeżania,
  `session_revoked`); mogą zostać tylko zmiany, których serwer jeszcze nie ma, i zobaczyć (oraz wysłać) może je wyłącznie ta
  sama osoba. Odpowiedzi i zmiany z jednej sesji nie mogą trafić do danych ani na konto innej.
- Hasła: minimum 10 znaków, przechowywane jako Argon2id.
- Pierwsze konto administratora tworzy serwer przy starcie ze zmiennych środowiskowych.
- Logowanie ma limit prób (`429`).
- **Zmiana hasła** (`POST /me/password`, z obecnym hasłem) kończy wszystkie inne sesje tej osoby.
- **Konto bez zaproszenia:** administrator może je założyć od ręki (`POST /users`: nazwa, e-mail, hasło). Serwer nic wtedy nie
  wysyła i nie sprawdza adresu — odpowiada za niego administrator.
- **Poczta** jest opcjonalna (`Health.mail`). Bez niej zaproszenia i linki do nowego hasła przekazuje się samodzielnie.
- **Potwierdzenie adresu:** konto powstaje dopiero po podaniu kodu z wiadomości (`POST /auth/register/code`, potem `emailCode`
  w `/auth/register`): 6 cyfr, 15 minut, 5 prób. Link z zaproszenia wysłanego mailem ma osobny token, który sam potwierdza
  adres; link pokazany administratorowi tego nie dowodzi. O potrzebie kodu mówi `InviteCheck.confirmEmail`.
- **Zapomniane hasło:** `POST /auth/password-reset/request` wysyła na adres konta link ważny godzinę. Odpowiedź i jej czas nie
  zdradzają, czy konto istnieje; na jeden adres wychodzi najwyżej 5 wiadomości na 15 minut. Kolejna prośba nie unieważnia
  poprzednich linków, użycie jednego — unieważnia wszystkie.
- **Link od administratora** (`POST /users/{id}/password-reset`), przekazywany samodzielnie, jest ważny 3 dni i zastępuje
  poprzednie. Każdy link działa raz; token jest po „#”, więc nie trafia do logów.
  Strona `/reset` ustawia hasło (`POST /auth/password-reset`), co kończy wszystkie sesje tej osoby. W bazie jest tylko skrót tokenu.

## 9. Błędy

Wszystkie błędy HTTP mają format **Problem Details** (RFC 9457, `application/problem+json`)
z dodatkowym polem `code`:

| `code` | Status | Kiedy |
|---|---|---|
| `validation_failed` | 400 | niepoprawne dane (szczegóły w `errors`) |
| `unauthorized` | 401 | brak lub nieprawidłowy access token |
| `invalid_credentials` | 401 | zły e-mail lub hasło |
| `token_expired` | 401 | access token wygasł — odśwież |
| `session_revoked` | 401 | sesja zakończona — zaloguj ponownie |
| `forbidden` | 403 | brak uprawnień |
| `not_found` | 404 | nie ma takiego zasobu |
| `invite_invalid` | 400 | zaproszenie nieważne lub wykorzystane |
| `reset_invalid` | 400 | link do zmiany hasła nieważny, wykorzystany albo zastąpiony nowszym |
| `email_code_required` | 400 | przy zakładaniu konta brakuje kodu potwierdzającego adres |
| `email_code_invalid` | 400 | zły kod, kod wygasł albo skończyły się próby |
| `mail_disabled` | 409 | ten serwer nie wysyła poczty |
| `mail_failed` | 503 | serwer poczty nie przyjął wiadomości |
| `email_taken` | 409 | konto z tym e-mailem już istnieje |
| `cursor_expired` | 410 | kursor synchronizacji zbyt stary |
| `hash_mismatch` | 400 | skrót przesłanego pliku się nie zgadza |
| `payload_too_large` | 413 | plik lub paczka zmian za duża |
| `rate_limited` | 429 | za dużo prób |

Odrzucenie pojedynczej zmiany w `/sync/push` **nie** jest błędem HTTP — to wynik `rejected` w odpowiedzi `200`.

## 10. Wspólne przypadki testowe (`fixtures/`)

| Plik | Co sprawdza | Kto używa |
|---|---|---|
| `fractional-index.json` | `keyBetween(a, b)`: wyniki, błędne wejścia, dopisywanie na końcu i początku | serwer, Android, web |
| `derived-ids.json` | wyliczanie UUIDv3 dla kopii konfliktowych i `noteTag` | serwer, Android, web |
| `sync/*.json` | reguły z rozdziału 6.1: stan początkowy → push → oczekiwane wyniki i stan końcowy | serwer |

Każdy scenariusz `sync/*.json` ma postać:

```json
{
  "name": "…", "description": "…",
  "given": { "now": "…", "seq": 12, "users": [ … ], "records": [ … ] },
  "when":  [ { "userId": "…", "changes": [ … ] }, … ],
  "then":  { "responses": [ { "results": [ … ] }, … ], "seq": 15, "records": [ … ], "revocations": [ … ] }
}
```

- `when` to kolejne żądania `POST /sync/push` (np. najpierw Anna, potem Bartek na starszej wersji),
  a `then.responses` — odpowiedzi na nie, w tej samej kolejności.
- `given.now` to czas serwera do wstrzyknięcia w testach (`Clock`).
- `then.records` to **pełny** stan wszystkich rekordów po operacjach (posortowany po `entity`, `id`).
- `then.revocations` to wpisy utraty dostępu `{ seq, userId, entity, id }` powstałe podczas operacji.

Scenariusze obejmują m.in.: utworzenie notatki z blokami offline, scalenie równoległych zmian różnych pól,
kopię konfliktową, przywrócenie usuniętego bloku, odrzucenie usunięcia po cudzej edycji, ponowne
wysłanie tej samej operacji, uprawnienia (viewer, osoba spoza notatnika), kaskadowe usunięcie notatki
i tagowanie tej samej notatki na dwóch urządzeniach.

Pliki w `fixtures/` są generowane — nie edytuj ich ręcznie:

```
node api/tools/build-fixtures.mjs           # wygeneruj ponownie
node api/tools/build-fixtures.mjs --check   # sprawdź, czy są aktualne (np. w CI)
python api/tools/check-contract.py api      # spójność openapi.yaml i przypadków testowych
```

Testy serwera dodatkowo sprawdzają **każdą odpowiedź HTTP** względem `openapi.yaml` (status, typ treści, schemat JSON).

Scenariusze definiuje się w [`tools/build-fixtures.mjs`](tools/build-fixtures.mjs), a reguły
synchronizacji liczy implementacja referencyjna [`tools/sync-model.mjs`](tools/sync-model.mjs).

## 11. Na później (poza wersją 0.1)

- Szyfrowanie end-to-end (serwer już teraz nie potrzebuje czytać treści).
- OCR obrazów (`attachment.ocrText`, liczony na urządzeniu).
- Historia wersji notatki.
- Przypomnienia.
- Linki między notatkami `[[…]]`.
- Udostępnianie notatki przez publiczny link.
- Scenariusze testowe dla `pull` (widoczność rekordów, członkostwa, `410`).

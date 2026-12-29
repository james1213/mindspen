# Format `.mindspen` (wersja 1)

Pełny zapis notatek do jednego pliku: do kopii, przenosin między kontami albo serwerami i do odczytu innym programem.
Plik to zwykły **ZIP** (po zmianie rozszerzenia na `.zip` otworzy go każdy archiwizer), teksty w UTF-8:

| Ścieżka | Zawartość |
|---|---|
| `mindspen.json` | wersja formatu i lista notatników |
| `notes.ndjson` | notatki — jeden obiekt JSON w linii |
| `files/<sha256>` | oryginały i miniatury załączników; nazwa to skrót SHA-256 bajtów |

Pola z wartością domyślną są pomijane. Aplikacja zapisuje ZIP bez kompresji, a czyta także spakowany ponownie (deflate).
Bez ZIP64: najwyżej 4 GB i 65 534 pliki.

## `mindspen.json`

```json
{
  "format": "mindspen",
  "version": 1,
  "app": "0.9.7",
  "exportedAt": "2026-12-29T16:00:00.000Z",
  "notes": 2,
  "notebooks": [
    { "id": "0193…", "name": "Skrzynka", "inbox": true },
    { "id": "0194…", "name": "Dom" }
  ]
}
```

`version` rośnie tylko przy zmianach, których starsza aplikacja nie umie odczytać — taki plik odrzuca. Nieznane pola
są ignorowane, więc nowe, nieobowiązkowe pola nie zmieniają wersji.

## `notes.ndjson`

```json
{
  "id": "0195…", "notebook": "0194…", "title": "Zakupy", "pinned": true,
  "createdAt": "2026-12-01T10:00:00.000Z", "editedAt": "2026-12-02T10:00:00.000Z", "tags": ["dom"],
  "blocks": [
    { "text": "Na sobotę", "marks": [{ "type": "bold", "start": 0, "end": 2 }] },
    { "type": "checkbox", "text": "Mleko", "checked": true, "group": 1 },
    { "type": "checkbox", "text": "Chleb", "indent": 1, "group": 1 },
    { "type": "image", "text": "podpis", "file": { "sha256": "…", "mimeType": "image/jpeg", "fileName": "paragon.jpg",
      "size": 12345, "width": 800, "height": 600, "thumbnail": "…" } }
  ]
}
```

(W pliku każda notatka jest w jednej linii.)

- Typy linii i formatowanie (`marks`) — jak w [`../api/README.md`](../api/README.md), rozdział 4. Brak `type` = `paragraph`.
- Brak `title` — tytułem jest pierwsza niepusta linijka.
- `group` — numer w obrębie notatki; sąsiednie linie z tym samym numerem to jeden przesuwany blok.
- `conflictOf` — kopia konfliktowa; numer linii (od 0), której dotyczy.
- `language` — język bloku kodu.

## Czego nie ma w pliku

Notatek z kosza, listy osób z dostępem do wspólnych notatników i ustawień urządzenia (motyw, skróty).

## Import

- Notatnik z pliku trafia do notatnika o tym samym `id` albo nazwie (jeśli wolno w nim pisać), a gdy go nie ma — jest
  tworzony. Skrzynka trafia do Skrzynki.
- Notatki dostają nowe identyfikatory. Domyślnie pomijane są te, które już tu są: to samo `id` albo ta sama chwila
  utworzenia i ten sam tytuł.
- Pliki są sprawdzane skrótem SHA-256; w miejscu brakującego zostaje linia „[Brak pliku: nazwa]”.
- Wartości spoza dozwolonych zakresów są poprawiane albo pomijane, a uszkodzone notatki — zgłaszane.

Kod: web — `src/native/`, `src/core/zip.ts`; Android — `transfer/` (`NativeFormat.kt`, `NotesExporter.kt`, `NotesImporter.kt`).
Wspólne przypadki testowe obu aplikacji: [`../api/fixtures/transfer`](../api/fixtures/transfer).

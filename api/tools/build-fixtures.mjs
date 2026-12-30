// Generuje api/fixtures/*.json z implementacji referencyjnej.
//   node api/tools/build-fixtures.mjs           -> zapisuje pliki
//   node api/tools/build-fixtures.mjs --check   -> sprawdza, czy pliki są aktualne (kod wyjścia 1, jeśli nie)
import { mkdirSync, readFileSync, writeFileSync, existsSync, readdirSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { keyBetween, OrderKeyError } from './fractional-index.mjs';
import { conflictCopyId, nameUuid, noteTagId } from './derived-ids.mjs';
import { makeRecord, notebookMemberId, noteMemberId, SyncServer } from './sync-model.mjs';

const FIXTURES = join(dirname(fileURLToPath(import.meta.url)), '..', 'fixtures');
const CHECK = process.argv.includes('--check');

// =====================================================================================
// Indeksy ułamkowe
// =====================================================================================
function fractionalIndexFixture() {
  const between = [
    [null, null], ['a0', null], [null, 'a0'], ['a0', 'a1'], ['a1', 'a2'], ['a0', 'a0V'],
    ['a0V', 'a1'], ['Zz', 'a0'], ['Zz', 'a01'], [null, 'a0V'], ['a0', 'a01'], ['a01', 'a02'],
    ['az', null], ['az', 'b00'], ['a1', 'b00'], ['b0z', null], ['Yzz', null], ['Yzy', 'Yzz'],
    [null, 'A00000000000000000000000001'], ['zzzzzzzzzzzzzzzzzzzzzzzzzzz', null],
    ['a0', 'a0000001'], ['a1Vxyz', 'a1W'],
  ].map(([a, b]) => {
    const expected = keyBetween(a, b);
    if ((a !== null && !(a < expected)) || (b !== null && !(expected < b))) {
      throw new Error(`keyBetween(${a}, ${b}) = ${expected} nie leży pomiędzy`);
    }
    return { a, b, expected };
  });

  const invalid = [
    ['a0', 'a0', 'a >= b'],
    ['a1', 'a0', 'a >= b'],
    ['', null, 'pusty klucz'],
    ['a00', null, 'część ułamkowa kończy się zerem'],
    ['a1V0', null, 'część ułamkowa kończy się zerem'],
    ['b0', null, 'część całkowita za krótka ("b" wymaga 3 znaków)'],
    ['a', null, 'część całkowita za krótka'],
    ['A00000000000000000000000000', null, 'najmniejsza liczba całkowita jest zarezerwowana'],
    ['a-', null, 'niedozwolony znak'],
    [null, '0a', 'niedozwolona głowa klucza'],
  ].map(([a, b, why]) => {
    try {
      const got = keyBetween(a, b);
      throw new Error(`expected error for (${a}, ${b}), got ${got}`);
    } catch (e) {
      if (!(e instanceof OrderKeyError)) throw e;
      return { a, b, why };
    }
  });

  const sequence = (n, step) => {
    const keys = [];
    let last = null;
    for (let i = 0; i < n; i++) {
      const next = step(last);
      if (last !== null && next === last) throw new Error(`sekwencja stoi w miejscu na ${next}`);
      keys.push((last = next));
    }
    return keys;
  };

  return {
    description:
      'Wektory testowe dla keyBetween(a, b) — api/README.md, rozdział 4. null = brak sąsiada. ' +
      '"invalid": wywołanie musi zgłosić błąd. Sekwencje: kolejne wywołania z wynikiem poprzedniego.',
    alphabet: '0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz',
    between,
    invalid,
    sequences: {
      append: { description: 'keyBetween(poprzedni, null) — dopisywanie na końcu', keys: sequence(70, (p) => keyBetween(p, null)) },
      prepend: { description: 'keyBetween(null, poprzedni) — dopisywanie na początku', keys: sequence(70, (p) => keyBetween(null, p)) },
      insertAfterFirst: {
        description: 'keyBetween("a0", poprzedni), zaczynając od poprzedni = "a1" — wstawianie zawsze zaraz za pierwszym',
        keys: sequence(30, (p) => keyBetween('a0', p ?? 'a1')),
      },
    },
  };
}

// =====================================================================================
// Identyfikatory wyliczane
// =====================================================================================
function derivedIdsFixture() {
  const op1 = '0190a000-0000-7000-8009-000000000001';
  const note = '0190a000-0000-7000-8002-000000000001';
  const tag = '0190a000-0000-7000-8004-000000000001';
  const nb = '0190a000-0000-7000-8001-000000000002';
  const user = '0190a000-0000-7000-8000-0000000000b1';
  return {
    description:
      'UUIDv3 = MD5 z bajtów UTF-8 nazwy, bez przestrzeni nazw (Java: UUID.nameUUIDFromBytes). ' +
      'UUID w nazwach małymi literami — api/README.md, rozdział 2.',
    nameUuid: ['hello', 'zażółć gęślą jaźń', ''].map((name) => ({ name, expected: nameUuid(name) })),
    conflictCopy: [{ opId: op1, name: `conflict-copy:${op1}`, expected: conflictCopyId(op1) }],
    noteTag: [{ noteId: note, tagId: tag, name: `note-tag:${note}:${tag}`, expected: noteTagId(note, tag) }],
    notebookMember: [{ notebookId: nb, userId: user, name: `notebook-member:${nb}:${user}`, expected: notebookMemberId(nb, user) }],
    noteMember: [{ noteId: note, userId: user, name: `note-member:${note}:${user}`, expected: noteMemberId(note, user) }],
  };
}

// =====================================================================================
// Scenariusze synchronizacji
// =====================================================================================
const T0 = '2026-12-01T09:00:00Z';
const NOW = '2026-12-08T12:00:00Z';
const uid = (group, n) => `0190a000-0000-7000-${group}-${String(n).padStart(12, '0')}`;

const ANNA = uid('8000', 'a1');
const BARTEK = uid('8000', 'b1');
const CELINA = uid('8000', 'c1');
const DAWID = uid('8000', 'd1');
const USERS = [
  { id: ANNA, displayName: 'Anna' },
  { id: BARTEK, displayName: 'Bartek' },
  { id: CELINA, displayName: 'Celina' },
  { id: DAWID, displayName: 'Dawid' },
];

const INBOX_ANNA = uid('8001', 1);
const FAMILY = uid('8001', 2);
const INBOX_DAWID = uid('8001', 3);
const SHOPPING = uid('8002', 1);
const B_TITLE = uid('8003', 1);
const B_MILK = uid('8003', 2);
const B_BREAD = uid('8003', 3);
const op = (n) => uid('8009', n);

function baseWorld() {
  let seq = 0;
  const meta = (by = ANNA) => ({
    version: 1, seq: ++seq, createdAt: T0, createdBy: by, updatedAt: T0, updatedBy: by, deleted: false,
  });
  const member = (notebookId, userId, role, by = ANNA) => makeRecord('notebookMember', {
    id: notebookMemberId(notebookId, userId), notebookId, userId, role,
    displayName: USERS.find((u) => u.id === userId).displayName, ...meta(by),
  });
  const block = (id, position, type, text) => makeRecord('block', {
    id, noteId: SHOPPING, position, type, text, marks: [], level: type === 'heading' ? 1 : null, indent: 0,
    checked: false, language: null, attachmentId: null, conflictOf: null, contentVersion: 1, ...meta(),
  });
  const records = [
    makeRecord('notebook', { id: INBOX_ANNA, kind: 'inbox', name: 'Skrzynka', icon: null, ownerId: ANNA, ...meta() }),
    member(INBOX_ANNA, ANNA, 'owner'),
    makeRecord('notebook', { id: INBOX_DAWID, kind: 'inbox', name: 'Skrzynka', icon: null, ownerId: DAWID, ...meta(DAWID) }),
    member(INBOX_DAWID, DAWID, 'owner', DAWID),
    makeRecord('notebook', { id: FAMILY, kind: 'regular', name: 'Rodzina', icon: '🏠', ownerId: ANNA, ...meta() }),
    member(FAMILY, ANNA, 'owner'),
    member(FAMILY, BARTEK, 'editor'),
    member(FAMILY, CELINA, 'viewer'),
    makeRecord('note', { id: SHOPPING, notebookId: FAMILY, pinned: false, trashedAt: null, editedAt: T0, ...meta() }),
    block(B_TITLE, 'a0', 'heading', 'Zakupy'),
    block(B_MILK, 'a1', 'checkbox', 'Mleko'),
    block(B_BREAD, 'a2', 'checkbox', 'Chleb'),
  ];
  return { now: NOW, seq, users: USERS, records };
}

/** Świat z notatką „Zakupy” udostępnioną dodatkowo Dawidowi, który nie należy do notatnika „Rodzina”. */
const sharedWithDawid = (role) => (world) => {
  world.records.push(makeRecord('noteMember', {
    id: noteMemberId(SHOPPING, DAWID), noteId: SHOPPING, userId: DAWID, role, displayName: 'Dawid', ownerName: 'Anna',
    version: 1, seq: ++world.seq, createdAt: T0, createdBy: ANNA, updatedAt: T0, updatedBy: ANNA, deleted: false,
  }));
};

const change = (n, entity, id, baseVersion, patch) => ({ opId: op(n), entity, id, baseVersion, patch });
const push = (userId, ...changes) => ({ userId, changes });

const SCENARIOS = [
  {
    name: '01-create-note-with-blocks',
    description: 'Bartek tworzy offline notatkę z dwoma blokami we wspólnym notatniku i wysyła je w jednej paczce.',
    when: [push(BARTEK,
      change(1, 'note', uid('8002', 2), 0, { notebookId: FAMILY, createdAt: '2026-12-08T07:15:00Z', editedAt: '2026-12-08T07:16:00Z' }),
      change(2, 'block', uid('8003', 10), 0, { noteId: uid('8002', 2), position: 'a0', type: 'paragraph', text: 'Pomysł na prezent dla mamy', marks: [{ type: 'bold', start: 0, end: 6 }], createdAt: '2026-12-08T07:15:00Z' }),
      change(3, 'block', uid('8003', 11), 0, { noteId: uid('8002', 2), position: 'a1', type: 'checkbox', text: 'Sprawdzić ceny', marks: [], createdAt: '2026-12-08T07:16:00Z' }),
    )],
  },
  {
    name: '02-update-current-version',
    description: 'Anna zmienia tekst bloku, znając aktualną wersję — zmiana zastosowana, contentVersion = nowa wersja.',
    when: [push(ANNA, change(1, 'block', B_MILK, 1, { text: 'Mleko 2%', marks: [] }))],
  },
  {
    name: '03-stale-non-content-merge',
    description: 'Anna poprawia tekst, a Bartek (na starszej wersji) odhacza tę samą pozycję. Oba pola zostają zachowane.',
    when: [
      push(ANNA, change(1, 'block', B_MILK, 1, { text: 'Mleko 2%', marks: [] })),
      push(BARTEK, change(2, 'block', B_MILK, 1, { checked: true })),
    ],
  },
  {
    name: '04-content-conflict-copy',
    description: 'Anna i Bartek offline zmieniają tekst tego samego bloku. Oryginał zachowuje tekst Anny i odhaczenie Bartka, tekst Bartka trafia do kopii konfliktowej zaraz za oryginałem.',
    when: [
      push(ANNA, change(1, 'block', B_MILK, 1, { text: 'Mleko 2%', marks: [] })),
      push(BARTEK, change(2, 'block', B_MILK, 1, { text: 'Mleko bez laktozy', marks: [{ type: 'italic', start: 6, end: 17 }], checked: true })),
    ],
  },
  {
    name: '05-same-content-no-conflict',
    description: 'Dwie osoby wpisały identyczny tekst — nie ma konfliktu ani nowej wersji.',
    when: [
      push(ANNA, change(1, 'block', B_MILK, 1, { text: 'Mleko 2%', marks: [] })),
      push(BARTEK, change(2, 'block', B_MILK, 1, { text: 'Mleko 2%', marks: [] })),
    ],
  },
  {
    name: '06-stale-content-after-non-content-change',
    description: 'Anna odhacza pozycję, a Bartek (na starszej wersji) poprawia jej tekst. Treść nie zmieniła się od jego wersji, więc nie ma konfliktu.',
    when: [
      push(ANNA, change(1, 'block', B_MILK, 1, { checked: true })),
      push(BARTEK, change(2, 'block', B_MILK, 1, { text: 'Mleko owsiane', marks: [] })),
    ],
  },
  {
    name: '07-edit-restores-deleted-block',
    description: 'Anna usuwa blok, a Bartek, nie wiedząc o tym, zmienia jego tekst — blok wraca z tekstem Bartka.',
    when: [
      push(ANNA, change(1, 'block', B_BREAD, 1, { deleted: true })),
      push(BARTEK, change(2, 'block', B_BREAD, 1, { text: 'Chleb razowy', marks: [] })),
    ],
  },
  {
    name: '08-non-content-edit-on-deleted-block',
    description: 'Anna usuwa blok, a Bartek go odhacza — zmiana bez treści na usuniętym bloku jest odrzucana.',
    when: [
      push(ANNA, change(1, 'block', B_BREAD, 1, { deleted: true })),
      push(BARTEK, change(2, 'block', B_BREAD, 1, { checked: true })),
    ],
  },
  {
    name: '09-delete-rejected-after-concurrent-edit',
    description: 'Anna zmienia tekst, a Bartek (na starszej wersji) usuwa blok — usunięcie odrzucone, żeby nie stracić tekstu Anny.',
    when: [
      push(ANNA, change(1, 'block', B_MILK, 1, { text: 'Mleko 2%', marks: [] })),
      push(BARTEK, change(2, 'block', B_MILK, 1, { deleted: true })),
    ],
  },
  {
    name: '10-delete-after-non-content-change',
    description: 'Anna odhacza pozycję, a Bartek (na starszej wersji) ją usuwa — treść się nie zmieniła, więc usunięcie przechodzi.',
    when: [
      push(ANNA, change(1, 'block', B_MILK, 1, { checked: true })),
      push(BARTEK, change(2, 'block', B_MILK, 1, { deleted: true })),
    ],
  },
  {
    name: '11-idempotent-retry',
    description: 'Telefon Anny nie dostał odpowiedzi i wysyła tę samą operację ponownie — ten sam wynik, bez drugiej zmiany.',
    when: [
      push(ANNA, change(1, 'block', B_MILK, 1, { text: 'Mleko 2%', marks: [] })),
      push(ANNA, change(1, 'block', B_MILK, 1, { text: 'Mleko 2%', marks: [] })),
    ],
  },
  {
    name: '12-viewer-forbidden',
    description: 'Celina ma rolę viewer — nie może zmieniać, ale dostaje aktualny stan rekordu.',
    when: [push(CELINA, change(1, 'block', B_MILK, 1, { checked: true }))],
  },
  {
    name: '13-outsider-forbidden',
    description: 'Dawid nie jest członkiem notatnika — odrzucenie bez ujawniania rekordu.',
    when: [push(DAWID, change(1, 'block', B_MILK, 1, { checked: true }))],
  },
  {
    name: '14-invalid-base-version',
    description: 'Klient podaje wersję nowszą niż na serwerze — błąd klienta.',
    when: [push(ANNA, change(1, 'block', B_MILK, 5, { checked: true }))],
  },
  {
    name: '15-immutable-field',
    description: 'Próba przeniesienia bloku do innej notatki — noteId jest niezmienne.',
    when: [push(ANNA, change(1, 'block', B_MILK, 1, { noteId: uid('8002', 99) }))],
  },
  {
    name: '16-create-block-parent-not-found',
    description: 'Blok w notatce, której serwer nie zna (np. notatka nie została wysłana wcześniej).',
    when: [push(ANNA, change(1, 'block', uid('8003', 20), 0, { noteId: uid('8002', 99), position: 'a0', text: 'Sierota', marks: [] }))],
  },
  {
    name: '17-delete-note-cascades',
    description: 'Anna przenosi notatkę do kosza, a potem usuwa ją trwale — jej bloki są usuwane razem z nią.',
    when: [
      push(ANNA, change(1, 'note', SHOPPING, 1, { trashedAt: '2026-12-08T11:00:00Z' })),
      push(ANNA, change(2, 'note', SHOPPING, 2, { deleted: true })),
    ],
  },
  {
    name: '18-delete-note-not-in-trash',
    description: 'Trwałe usunięcie notatki spoza kosza jest odrzucane.',
    when: [push(ANNA, change(1, 'note', SHOPPING, 1, { deleted: true }))],
  },
  {
    name: '19-create-notebook-adds-owner',
    description: 'Bartek tworzy własny notatnik — serwer dodaje mu członkostwo właściciela.',
    when: [push(BARTEK, change(1, 'notebook', uid('8001', 10), 0, { name: 'Praca', icon: '💼', createdAt: '2026-12-08T10:00:00Z' }))],
  },
  {
    name: '20-note-tag-same-on-two-devices',
    description: 'Bartek taguje notatkę na telefonie, a potem na laptopie robi to samo offline. Id powiązania jest wyliczane, więc nie powstaje duplikat.',
    when: [
      push(BARTEK,
        change(1, 'tag', uid('8004', 1), 0, { name: 'dom' }),
        change(2, 'noteTag', noteTagId(SHOPPING, uid('8004', 1)), 0, { noteId: SHOPPING, tagId: uid('8004', 1) })),
      push(BARTEK, change(3, 'noteTag', noteTagId(SHOPPING, uid('8004', 1)), 0, { noteId: SHOPPING, tagId: uid('8004', 1) })),
    ],
  },
  {
    name: '21-move-note-requires-target-permission',
    description: 'Bartek próbuje przenieść wspólną notatkę do Skrzynki Anny, do której nie ma dostępu.',
    when: [push(BARTEK, change(1, 'note', SHOPPING, 1, { notebookId: INBOX_ANNA }))],
  },
  {
    name: '23-move-note-revokes-access',
    description: 'Anna przenosi wspólną notatkę do swojej Skrzynki. Bloki dostają nowy seq, a Bartek i Celina — informację o utracie dostępu do notatki i jej bloków.',
    when: [push(ANNA, change(1, 'note', SHOPPING, 1, { notebookId: INBOX_ANNA }))],
  },
  {
    name: '24-delete-notebook-cascades-members',
    description: 'Bartek tworzy notatnik i od razu go usuwa (jest pusty) — jego członkostwo też jest usuwane.',
    when: [
      push(BARTEK, change(1, 'notebook', uid('8001', 10), 0, { name: 'Na chwilę' })),
      push(BARTEK, change(2, 'notebook', uid('8001', 10), 1, { deleted: true })),
    ],
  },
  {
    name: '25-delete-non-empty-notebook',
    description: 'Notatnika z notatkami nie da się usunąć.',
    when: [push(ANNA, change(1, 'notebook', FAMILY, 1, { deleted: true }))],
  },
  {
    name: '26-unknown-patch-field',
    description: 'Łatka z polem spoza schematu (tu: kind, ustawiane tylko przez serwer) jest odrzucana.',
    when: [push(ANNA, change(1, 'notebook', FAMILY, 1, { kind: 'inbox' }))],
  },
  {
    name: '22-delete-inbox-forbidden',
    description: 'Skrzynki nie da się usunąć.',
    when: [push(ANNA, change(1, 'notebook', INBOX_ANNA, 1, { deleted: true }))],
  },
  {
    name: '28-mark-values',
    description: 'Kolor, czcionka i rozmiar fragmentu tekstu (formatowanie z wartością) są przyjmowane; nieznany kolor — odrzucany.',
    when: [
      push(ANNA, change(1, 'block', B_MILK, 1, {
        text: 'Mleko 2%', marks: [
          { type: 'color', start: 0, end: 5, value: 'red' },
          { type: 'font', start: 0, end: 8, value: 'serif' },
          { type: 'size', start: 6, end: 8, value: 'large' },
        ],
      })),
      push(ANNA, change(2, 'block', B_MILK, 2, { text: 'Mleko 2%', marks: [{ type: 'color', start: 0, end: 5, value: 'pink' }] })),
    ],
  },
  {
    name: '27-note-title',
    description: 'Anna nadaje notatce własny tytuł, a potem go czyści (null = tytuł z pierwszej linijki). Za długi tytuł jest odrzucany.',
    when: [
      push(ANNA, change(1, 'note', SHOPPING, 1, { title: 'Zakupy na sobotę' })),
      push(ANNA, change(2, 'note', SHOPPING, 2, { title: null })),
      push(ANNA, change(3, 'note', SHOPPING, 3, { title: 'x'.repeat(201) })),
    ],
  },
  {
    name: '29-block-group',
    description: 'Anna łączy dwie linie w grupę (wspólny groupId), a potem wyjmuje jedną z grupy (null).',
    when: [
      push(ANNA,
        change(1, 'block', B_MILK, 1, { groupId: uid('8009', 1) }),
        change(2, 'block', B_BREAD, 1, { groupId: uid('8009', 1) })),
      push(ANNA, change(3, 'block', B_BREAD, 2, { groupId: null })),
    ],
  },
  {
    name: '30-trash-and-delete-in-one-patch',
    description: 'Anna przenosi notatkę do kosza i od razu ją usuwa; klient scalił obie zmiany w jedną łatkę (razem z przeniesieniem do innego notatnika).',
    when: [push(ANNA, change(1, 'note', SHOPPING, 1, { notebookId: INBOX_ANNA, trashedAt: '2026-12-08T11:00:00Z', deleted: true }))],
  },
  {
    name: '31-stale-trash-and-delete-in-one-patch',
    description: 'Jak wyżej, ale Bartek zmienił w tym czasie notatkę — usunięcie jest odrzucane, żeby nie skasować zmian, których Anna nie widziała.',
    when: [
      push(BARTEK, change(1, 'note', SHOPPING, 1, { title: 'Zakupy na święta' })),
      push(ANNA, change(2, 'note', SHOPPING, 1, { trashedAt: '2026-12-08T11:00:00Z', deleted: true })),
    ],
  },
  {
    name: '32-shared-note-editor',
    description: 'Dawid ma dostęp tylko do jednej notatki (rola editor): zmienia jej tytuł i treść, dodaje linię i swój tag.',
    given: sharedWithDawid('editor'),
    when: [push(DAWID,
      change(1, 'note', SHOPPING, 1, { title: 'Zakupy na sobotę', editedAt: '2026-12-08T11:00:00Z' }),
      change(2, 'block', B_MILK, 1, { text: 'Mleko owsiane', marks: [] }),
      change(3, 'block', uid('8003', 10), 0, { noteId: SHOPPING, position: 'a3', type: 'checkbox', text: 'Jajka', marks: [] }),
      change(4, 'tag', uid('8004', 1), 0, { name: 'sklep' }),
      change(5, 'noteTag', noteTagId(SHOPPING, uid('8004', 1)), 0, { noteId: SHOPPING, tagId: uid('8004', 1) }),
    )],
  },
  {
    name: '33-shared-note-editor-limits',
    description: 'Dawid (editor jednej notatki) nie może jej przenieść, przypiąć, wyrzucić ani usunąć, ani nic dodać w notatniku.',
    given: sharedWithDawid('editor'),
    when: [push(DAWID,
      change(1, 'note', SHOPPING, 1, { notebookId: INBOX_DAWID }),
      change(2, 'note', SHOPPING, 1, { pinned: true }),
      change(3, 'note', SHOPPING, 1, { trashedAt: '2026-12-08T11:00:00Z' }),
      change(4, 'note', SHOPPING, 1, { trashedAt: '2026-12-08T11:00:00Z', deleted: true }),
      change(5, 'note', uid('8002', 2), 0, { notebookId: FAMILY }),
      change(6, 'noteMember', noteMemberId(SHOPPING, DAWID), 1, { role: 'editor' }),
    )],
  },
  {
    name: '34-shared-note-viewer',
    description: 'Dawid może tylko czytać udostępnioną notatkę: zmiany są odrzucane, a rekord wraca, bo wolno mu go czytać.',
    given: sharedWithDawid('viewer'),
    when: [push(DAWID,
      change(1, 'block', B_MILK, 1, { text: 'Piwo', marks: [] }),
      change(2, 'note', SHOPPING, 1, { title: 'Moje' }),
      change(3, 'block', uid('8003', 10), 0, { noteId: SHOPPING, position: 'a3', text: 'Chipsy', marks: [] }),
    )],
  },
  {
    name: '35-move-shared-note-keeps-access',
    description: 'Anna przenosi notatkę do swojej Skrzynki: Bartek i Celina tracą dostęp, Dawid (dostęp do samej notatki) — nie.',
    given: sharedWithDawid('editor'),
    when: [push(ANNA, change(1, 'note', SHOPPING, 1, { notebookId: INBOX_ANNA }))],
  },
  {
    name: '36-delete-shared-note-cascades-members',
    description: 'Trwałe usunięcie notatki usuwa też dostęp Dawida.',
    given: sharedWithDawid('viewer'),
    when: [push(ANNA, change(1, 'note', SHOPPING, 1, { trashedAt: '2026-12-08T11:00:00Z', deleted: true }))],
  },
];

function buildScenario({ name, description, when, given: extend = () => {} }) {
  const given = baseWorld();
  extend(given);
  const server = new SyncServer({
    now: given.now, seq: given.seq, records: given.records,
    users: Object.fromEntries(given.users.map((u) => [u.id, u.displayName])),
  });
  const responses = when.map((req) => server.push(req.userId, req.changes));
  return {
    name,
    description,
    given,
    when,
    then: { responses, seq: server.seq, records: server.allRecords(), revocations: server.revocations },
  };
}

// =====================================================================================
// Zapis / sprawdzenie
// =====================================================================================
const outputs = new Map();
outputs.set('fractional-index.json', fractionalIndexFixture());
outputs.set('derived-ids.json', derivedIdsFixture());
for (const s of SCENARIOS) outputs.set(join('sync', `${s.name}.json`), buildScenario(s));

let stale = 0;
const expected = new Set();
for (const [rel, data] of outputs) {
  const path = join(FIXTURES, rel);
  expected.add(path);
  const text = JSON.stringify(data, null, 2) + '\n';
  if (CHECK) {
    if (!existsSync(path) || readFileSync(path, 'utf8') !== text) {
      console.error(`NIEAKTUALNY: ${rel}`);
      stale++;
    }
  } else {
    mkdirSync(dirname(path), { recursive: true });
    writeFileSync(path, text);
  }
}
if (CHECK) {
  for (const f of existsSync(join(FIXTURES, 'sync')) ? readdirSync(join(FIXTURES, 'sync')) : []) {
    if (!expected.has(join(FIXTURES, 'sync', f))) {
      console.error(`NADMIAROWY: sync/${f}`);
      stale++;
    }
  }
  if (stale) {
    console.error(`${stale} plik(ów) do odświeżenia: node api/tools/build-fixtures.mjs`);
    process.exit(1);
  }
  console.log(`OK: ${outputs.size} plików aktualnych`);
} else {
  console.log(`Zapisano ${outputs.size} plików w ${FIXTURES}`);
}

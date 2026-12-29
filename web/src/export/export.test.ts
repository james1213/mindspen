import { describe, expect, it } from 'vitest';
import { AppDb } from '../data/db';
import { LocalStore } from '../data/localStore';
import { NotesRepo } from '../data/notesRepo';
import type { Mark } from '../data/records';
import { enexNotes, isEnex } from '../import/enex';
import { enmlToBlocks } from '../import/enml';
import { importNoteFiles } from '../import/importFiles';
import { blocksToEnml, enexHeader, escapeXml, inlineEnml, toBase64, toEnexDate, type ExportBlock } from './enexWriter';
import { exportFileName } from './collect';
import { exportToEnex } from './evernoteExport';

const block = (type: ExportBlock['type'], text = '', extra: Partial<ExportBlock> = {}): ExportBlock =>
  ({ type, text, marks: [], level: null, indent: 0, checked: false, attachmentId: null, ...extra });
const noMedia = () => ({ missing: 'x' });
/** Eksport i ponowny import tych samych linii. */
const roundTrip = (blocks: ExportBlock[]) =>
  enmlToBlocks(blocksToEnml(blocks, noMedia)).blocks.map((b) => ({ ...b, attachmentId: null }));

describe('linie notatki → ENML', () => {
  it('wszystkie rodzaje linii wracają takie same po imporcie', () => {
    const blocks = [
      block('heading', 'Duży', { level: 1 }), block('heading', 'Mały', { level: 3 }),
      block('paragraph', 'Zażółć & <b> "gęślą" ]]> 🎄'), block('paragraph'), block('paragraph', 'dwie  spacje'),
      block('bullet', 'a'), block('bullet', 'a1', { indent: 1 }), block('numbered', 'a1x', { indent: 2 }), block('bullet', 'b'),
      block('numbered', 'raz'), block('numbered', 'dwa'), block('numbered'),
      block('checkbox', 'zrobione', { checked: true }), block('checkbox', 'nie'), block('checkbox', 'pod', { indent: 1, checked: true }),
      block('checkbox', 'od razu głęboko', { indent: 3 }),
      block('quote', 'cytat 1'), block('quote'), block('quote', 'cytat 2'), block('divider'),
      block('code', 'if (x) {'), block('code', '    go();'), block('code'), block('code', '}'), block('paragraph', 'koniec'),
    ];
    expect(roundTrip(blocks)).toEqual(blocks);
  });

  it('formatowanie, także nachodzące na siebie, wraca takie samo', () => {
    const text = 'pogrubiony i kursywa z linkiem oraz kolory';
    const marks: Mark[] = [
      { type: 'bold', start: 0, end: 20 }, { type: 'italic', start: 11, end: 30 }, { type: 'underline', start: 2, end: 4 },
      { type: 'strike', start: 3, end: 6 }, { type: 'highlight', start: 12, end: 15 }, { type: 'code', start: 40, end: 42 },
      { type: 'link', start: 13, end: 30, href: 'https://example.com/?a=1&b="2"' },
    ];
    const [b] = roundTrip([block('paragraph', text, { marks })]);
    expect(b.text).toBe(text);
    expect(new Set(b.marks.map((m) => JSON.stringify(m)))).toEqual(new Set(marks.map((m) => JSON.stringify(m))));
    expect(inlineEnml(text, marks).match(/<a /g)).toHaveLength(1); // jeden link, a nie po jednym na fragment
  });

  it.each([
    ...['red', 'orange', 'yellow', 'green', 'blue', 'purple', 'gray'].map((v) => ['color', v]),
    ...['serif', 'mono', 'hand'].map((v) => ['font', v]), ...['small', 'large', 'huge'].map((v) => ['size', v]),
  ] as [Mark['type'], string][])('%s: %s', (type, value) => {
    const marks = [{ type, start: 0, end: 3, value }];
    expect(roundTrip([block('paragraph', 'abc def', { marks })])[0].marks).toEqual(marks);
  });

  it('znaki niedozwolone w XML znikają, daty i base64 są poprawne', () => {
    expect(escapeXml('a\x00b\x0bc\ud83dd')).toBe('abc\ufffdd');
    expect(toEnexDate('2026-12-29T14:47:16.002Z')).toBe('20261229T144716Z');
    const bytes = Uint8Array.from({ length: 100_001 }, (_, i) => i % 251);
    expect(toBase64(bytes).join('')).toBe(Buffer.from(bytes).toString('base64'));
    expect(enexHeader('1', new Date('2026-01-02T03:04:05Z'))).toContain('export-date="20260102T030405Z"');
  });

  it('nazwy plików: bez znaków zakazanych w Windows i bez powtórzeń', () => {
    const used = new Set<string>();
    expect(['Dom: plany/2026?', 'dom plany 2026', '...', 'Dom plany 2026'].map((n) => exportFileName(n, 'enex', used)))
      .toEqual(['Dom plany 2026.enex', 'dom plany 2026 (2).enex', 'Notatnik.enex', 'Dom plany 2026 (3).enex']);
  });
});

describe('eksport z bazy', () => {
  const setup = (name: string) => {
    const db = new AppDb(`${name}-${Date.now()}`);
    const store = new LocalStore(db, () => 'me');
    return { db, store, repo: new NotesRepo(store, () => 'inbox', () => {}, () => 'me') };
  };
  const addFile = async (s: ReturnType<typeof setup>, noteId: string, sha: string, bytes: string, local: boolean) => {
    if (local) await s.db.files.put({ sha256: sha, data: new Blob([bytes]), addedAt: 1 });
    const image = { isImage: false, sha256: sha, mimeType: 'application/pdf', fileName: `${bytes}.pdf`, size: bytes.length, width: null, height: null, thumbnailSha256: null };
    await s.repo.addAttachment(noteId, null, image);
  };

  it('notatnik trafia do pliku i wraca przez import: tytuł, daty, tagi, pliki; bez kosza i pustych notatników', async () => {
    const s = setup('export');
    const nb = await s.repo.createNotebook('Dom');
    const empty = await s.repo.createNotebook('Pusty');
    const id = await s.repo.createNote('Pierwsza linia\ndruga', undefined, nb);
    await s.repo.setTitle(id, 'Mój & tytuł');
    await addFile(s, id, 'a'.repeat(64), 'lokalny', true);
    await addFile(s, id, 'b'.repeat(64), 'z serwera', false);
    await addFile(s, id, 'c'.repeat(64), 'zaginiony', false);
    const tag = await s.store.create('tag', { id: 't1', name: 'ważne, pilne', ownerId: 'me' });
    await s.store.create('noteTag', { id: 'nt1', noteId: id, tagId: tag.id, ownerId: 'me' });
    const untitled = await s.repo.createNote('Bez własnego tytułu', undefined, nb);
    await s.repo.moveToTrash(await s.repo.createNote('W koszu', undefined, nb));

    const progress: string[] = [];
    const r = await exportToEnex([nb, empty], {
      ...s, version: '1.2.3',
      download: async (sha) => {
        if (sha.startsWith('b')) return new Blob(['z serwera']);
        throw new Error('offline');
      },
    }, (p) => progress.push(`${p.done}/${p.total}`));
    expect(r).toMatchObject({ notes: 2, attachments: 2, aborted: false });
    expect(r.files.map((f) => [f.fileName, f.notes])).toEqual([['Dom.enex', 2]]);
    expect(r.problems).toEqual(['„Mój & tytuł”: zaginiony.pdf']);
    expect(progress.at(-1)).toBe('2/2');

    const text = await r.files[0].data.text();
    expect(isEnex(text)).toBe(true);
    const notes = [...enexNotes(text)];
    const original = (await s.db.notes.get(id))!;
    const n = notes.find((x) => x.title === 'Mój & tytuł')!;
    expect(notes.map((x) => x.title).sort()).toEqual(['Bez własnego tytułu', 'Mój & tytuł']);
    expect(n.tags).toEqual(['ważne pilne']);
    expect(n.created).toBe(`${original.createdAt.slice(0, 19)}.000Z`);
    expect(n.resources.map((x) => new TextDecoder().decode(x.data)).sort()).toEqual(['lokalny', 'z serwera']);
    expect(n.content).toContain('[Brak pliku: zaginiony.pdf]');
    expect(untitled).toBeTruthy();

    const t = setup('export-back');
    const back = await importNoteFiles([new File([text], r.files[0].fileName)], { kind: 'perFile' }, t);
    expect(back).toMatchObject({ notes: 2, attachments: 2, tags: 1, problems: [] });
    expect((await t.repo.notebooks()).map((x) => x.name)).toEqual(['Dom']);
    const again = (await t.db.notes.toArray()).find((x) => x.title === 'Mój & tytuł')!;
    expect((await t.repo.blocks(again.id)).map((b) => b.type).sort()).toEqual(['file', 'file', 'paragraph', 'paragraph', 'paragraph']);
  });

  it('przerwanie nie zostawia niepełnego pliku', async () => {
    const s = setup('export-abort');
    const nb = await s.repo.createNotebook('Dom');
    await s.repo.createNote('x', undefined, nb);
    const abort = new AbortController();
    abort.abort();
    const r = await exportToEnex([nb], { ...s, version: '1', download: async () => new Blob() }, undefined, abort.signal);
    expect(r).toMatchObject({ files: [], aborted: true });
  });
});

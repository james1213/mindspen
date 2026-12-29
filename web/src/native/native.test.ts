import { deflateRawSync } from 'node:zlib';
import { describe, expect, it } from 'vitest';
import { sha256Hex } from '../core/hash';
import { crc32, openZip, ZipError, ZipWriter } from '../core/zip';
import { AppDb } from '../data/db';
import { LocalStore } from '../data/localStore';
import { NotesRepo } from '../data/notesRepo';
import type { ExportDeps } from '../export/collect';
import { importNoteFiles } from '../import/importFiles';
import { MANIFEST, NOTES, parseManifest, parseNote } from './format';
import { exportToNative } from './nativeExport';

const enc = (s: string) => new TextEncoder().encode(s);
const dec = (b: Uint8Array | undefined) => b && new TextDecoder().decode(b);
let n = 0;

/** Konto z własną bazą i Skrzynką. */
async function account(me: string) {
  const db = new AppDb(`native-${Date.now()}-${++n}`);
  const store = new LocalStore(db, () => me);
  const inbox = `inbox-${me}`;
  const repo = new NotesRepo(store, () => inbox, () => {}, () => me);
  await store.put({ id: inbox, entity: 'notebook', kind: 'inbox', name: 'Skrzynka', ownerId: me, version: 1, seq: 1, createdAt: '', createdBy: me, updatedAt: '', updatedBy: me, deleted: false });
  const deps: ExportDeps = { repo, db, version: '9.9.9', download: async () => { throw new Error('offline'); } };
  return { db, store, repo, inbox, deps };
}
const asFile = (r: { files: { fileName: string; data: Blob }[] }) => new File([r.files[0].data], r.files[0].fileName);

describe('ZIP', () => {
  it('zapis i odczyt, suma kontrolna, uszkodzony plik', async () => {
    expect(crc32(enc('123456789'))).toBe(0xcbf43926);
    const zip = new ZipWriter();
    zip.add('a.txt', enc('Zażółć'));
    zip.add('files/pusty', new Uint8Array());
    const blob = zip.finish('application/zip');
    const read = await openZip(blob);
    expect(dec(await read('a.txt'))).toBe('Zażółć');
    expect((await read('files/pusty'))?.length).toBe(0);
    expect(await read('nie ma')).toBeUndefined();

    const bytes = new Uint8Array(await blob.arrayBuffer());
    bytes[36] ^= 1; // zmieniony bajt treści
    await expect((await openZip(new Blob([bytes])))('a.txt')).rejects.toThrow(ZipError);
    await expect(openZip(blob.slice(0, blob.size - 30))).rejects.toThrow(ZipError);
    await expect(openZip(new Blob(['PK']))).rejects.toThrow(ZipError);
  });

  it('czyta archiwum spakowane ponownie z kompresją', async () => {
    const text = enc('to samo '.repeat(500));
    const packed = new Uint8Array(deflateRawSync(text));
    const zip = new ZipWriter();
    zip.add('x', packed);
    const bytes = new Uint8Array(await zip.finish('').arrayBuffer());
    const v = new DataView(bytes.buffer);
    const central = 30 + 1 + packed.length;
    v.setUint16(central + 10, 8, true); // metoda: deflate
    v.setUint32(central + 16, crc32(text), true);
    expect(dec(await (await openZip(new Blob([bytes])))('x'))).toBe('to samo '.repeat(500));
  });
});

describe('format .mindspen', () => {
  it('przenosi wszystko na inne konto: bloki, przypięcia, notatniki, tagi, daty, pliki, kopie konfliktowe', async () => {
    const a = await account('a');
    const dom = await a.repo.createNotebook('Dom');
    await a.repo.createNotebook('Pusty');
    const id = await a.repo.createNote('raz\ndwa\ntrzy\ncztery', undefined, dom);
    const lines = await a.repo.blocks(id);
    await a.store.update('block', lines[1].id, { groupId: 'g1', type: 'checkbox', checked: true, indent: 2 });
    await a.store.update('block', lines[2].id, { groupId: 'g1', marks: [{ type: 'color', start: 0, end: 4, value: 'red' }], text: 'trzy' });
    await a.store.update('block', lines[3].id, { type: 'code', language: 'java', conflictOf: lines[0].id });
    await a.store.update('note', id, { pinned: true });
    const [image, thumb] = [enc('oryginał zdjęcia'), enc('miniatura')];
    const [sha, thumbSha] = [await sha256Hex(new Blob([image])), await sha256Hex(new Blob([thumb]))];
    await a.db.files.bulkPut([{ sha256: sha, data: new Blob([image]), addedAt: 1 }, { sha256: thumbSha, data: new Blob([thumb]), addedAt: 1 }]);
    await a.repo.addAttachment(id, null, { isImage: true, sha256: sha, mimeType: 'image/webp', fileName: 'kot.webp', size: image.length, width: 80, height: 60, thumbnailSha256: thumbSha });
    const tag = await a.store.create('tag', { id: 't1', name: 'ważne, pilne', ownerId: 'a' });
    await a.store.create('noteTag', { id: 'nt1', noteId: id, tagId: tag.id, ownerId: 'a' });
    await a.repo.createNote('W Skrzynce');
    await a.repo.moveToTrash(await a.repo.createNote('W koszu'));
    const all = (await a.repo.notebooks()).map((x) => x.notebook.id);

    const out = await exportToNative(all, a.deps);
    expect(out).toMatchObject({ notes: 2, attachments: 1, problems: [], aborted: false });
    expect(out.files).toHaveLength(1);
    expect(out.files[0].fileName).toMatch(/^Mind's Pen \d{4}-\d\d-\d\d\.mindspen$/);

    const b = await account('b');
    const back = await importNoteFiles([asFile(out)], { kind: 'perFile' }, b);
    expect(back).toMatchObject({ notes: 2, skipped: 0, attachments: 1, tags: 1, problems: [] });
    expect((await b.repo.notebooks()).map((x) => x.name)).toEqual(['Skrzynka', 'Dom', 'Pusty']);

    const from = (await a.db.notes.get(id))!;
    const note = (await b.db.notes.toArray()).find((x) => x.pinned)!;
    expect(note).toMatchObject({ title: null, pinned: true, createdAt: from.createdAt, editedAt: from.editedAt });
    expect((await b.db.notebooks.get(note.notebookId))?.name).toBe('Dom');
    const shape = async (acc: typeof a, noteId: string) => {
      const blocks = await acc.repo.blocks(noteId);
      const index = (x: string | null) => (x ? blocks.findIndex((y) => y.id === x) : null);
      return blocks.map((x) => ({
        type: x.type, text: x.text, marks: x.marks, level: x.level, indent: x.indent, checked: x.checked, language: x.language,
        group: x.groupId ? blocks.filter((y) => y.groupId === x.groupId).length : 0, conflictOf: index(x.conflictOf),
      }));
    };
    expect(await shape(b, note.id)).toEqual(await shape(a, id));
    const att = (await b.db.attachments.toArray())[0];
    expect(att).toMatchObject({ sha256: sha, thumbnailSha256: thumbSha, mimeType: 'image/webp', fileName: 'kot.webp', width: 80, height: 60, size: image.length });
    expect(await (await b.db.files.get(sha))!.data.text()).toBe('oryginał zdjęcia');
    expect((await b.db.uploads.toArray()).map((u) => u.sha256).sort()).toEqual([sha, thumbSha].sort());
    expect((await b.db.tags.toArray()).map((t) => t.name)).toEqual(['ważne, pilne']);
    expect((await b.repo.list('')).map((x) => x.title).sort()).toEqual(['W Skrzynce', 'raz']);

    // Drugi raz: nic się nie powiela — ani na nowym koncie, ani na tym, z którego był eksport
    for (const acc of [a, b]) {
      const again = await importNoteFiles([asFile(out)], { kind: 'perFile' }, acc);
      expect(again).toMatchObject({ notes: 0, skipped: 2 });
      expect((await acc.repo.notebooks()).map((x) => x.name)).toEqual(['Skrzynka', 'Dom', 'Pusty']);
    }
    // Świadomie jeszcze raz, do wybranego notatnika
    const copy = await importNoteFiles([asFile(out)], { kind: 'notebook', id: b.inbox }, b, undefined, undefined, false);
    expect(copy).toMatchObject({ notes: 2, skipped: 0, notebookIds: [b.inbox] });
  });

  it('rozpoznaje notatkę także po tym, jak serwer zapisał datę bez milisekund', async () => {
    const a = await account('a');
    const id = await a.repo.createNote('Z Evernote');
    await a.db.notes.update(id, { createdAt: '2023-01-05T08:15:00.000Z' });
    const out = await exportToNative([a.inbox], a.deps);
    const b = await account('b');
    await importNoteFiles([asFile(out)], { kind: 'perFile' }, b);
    await b.db.notes.toCollection().modify({ createdAt: '2023-01-05T08:15:00Z' }); // jak po synchronizacji
    expect(await importNoteFiles([asFile(out)], { kind: 'perFile' }, b)).toMatchObject({ notes: 0, skipped: 1 });
  });

  it('brakujący plik: zgłoszony przy eksporcie i imporcie, a w notatce zostaje informacja', async () => {
    const a = await account('a');
    const id = await a.repo.createNote('Umowa');
    await a.repo.addAttachment(id, null, { isImage: false, sha256: 'c'.repeat(64), mimeType: 'application/pdf', fileName: 'umowa.pdf', size: 5, width: null, height: null, thumbnailSha256: null });
    const out = await exportToNative([a.inbox], a.deps);
    expect(out.files[0].fileName).toBe('Skrzynka.mindspen');
    expect(out.problems).toEqual(['„Umowa”: umowa.pdf']);
    const b = await account('b');
    const back = await importNoteFiles([asFile(out)], { kind: 'perFile' }, b);
    expect(back.problems).toHaveLength(1);
    const [note] = await b.db.notes.toArray();
    expect((await b.repo.blocks(note.id)).map((x) => [x.type, x.text])).toContainEqual(['paragraph', '[Brak pliku: umowa.pdf]']);
  });

  it('notatka wyrzucona do kosza daje się odzyskać z pliku', async () => {
    const a = await account('a');
    const id = await a.repo.createNote('Ważne');
    const out = await exportToNative([a.inbox], a.deps);
    await a.repo.moveToTrash(id);
    expect(await importNoteFiles([asFile(out)], { kind: 'perFile' }, a)).toMatchObject({ notes: 1, skipped: 0 });
    expect((await a.repo.list('')).map((x) => x.title)).toEqual(['Ważne']);
  });

  it('nowsza wersja formatu, obcy ZIP i uszkodzone wpisy', async () => {
    const zipFile = (files: Record<string, string>) => {
      const zip = new ZipWriter();
      for (const [name, text] of Object.entries(files)) zip.add(name, enc(text));
      return new File([zip.finish('')], 'x.mindspen');
    };
    const a = await account('a');
    const run = (f: File) => importNoteFiles([f], { kind: 'perFile' }, a);
    expect((await run(zipFile({ [MANIFEST]: '{"format":"mindspen","version":2}', [NOTES]: '' }))).problems[0]).toContain('nowszej wersji');
    expect((await run(zipFile({ 'inne.txt': 'x' }))).problems[0]).toContain('nie jest plik');
    const ok = '{"id":"1","notebook":"?","createdAt":"2026-01-01T00:00:00Z","editedAt":"2026-01-01T00:00:00Z","blocks":[{"text":"dobra"}]}';
    const r = await run(zipFile({ [MANIFEST]: '{"format":"mindspen","version":1}', [NOTES]: `${ok}\n{zepsuta\n` }));
    expect(r).toMatchObject({ notes: 1, notebookIds: [a.inbox] });
    expect(r.problems[0]).toContain('uszkodzone notatki (1)');
  });

  it('wartości spoza zakresu są poprawiane — serwer odrzuciłby całą linię', () => {
    const note = parseNote(JSON.stringify({
      id: 'x', notebook: 'y', title: 't'.repeat(500), createdAt: 'kiedyś', tags: ['ok', 5],
      blocks: [
        { type: 'heading', level: 9, text: 'abc', indent: 99, marks: [
          { type: 'bold', start: 1, end: 50 }, { type: 'link', start: 0, end: 2, href: 'javascript:alert(1)' },
          { type: 'color', start: 0, end: 1, value: 'pstrokaty' }, { type: 'toString', start: 0, end: 1, value: 'x' }, { type: 'italic', start: 2, end: 2 },
        ] },
        { type: 'wideo', text: 5 }, { type: 'image', file: { sha256: '../../zly' } }, null,
      ],
    }))!;
    expect(note.title).toHaveLength(200);
    expect(note.tags).toEqual(['ok']);
    expect(Number.isNaN(Date.parse(note.createdAt))).toBe(false);
    expect(note.blocks[0]).toMatchObject({ level: 3, indent: 6, marks: [{ type: 'bold', start: 1, end: 3 }] });
    expect(note.blocks[0].marks).toHaveLength(1);
    expect(note.blocks.slice(1).map((b) => [b.type, b.text, b.file])).toEqual(Array(3).fill(['paragraph', '', undefined]));
    expect(parseNote('[]')).toBeNull();
    expect(() => parseManifest('zepsute')).toThrow('nie jest plik');
  });
});

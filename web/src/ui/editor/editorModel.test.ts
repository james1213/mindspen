import { beforeEach, describe, expect, it } from 'vitest';
import { AppDb } from '../../data/db';
import { LocalStore } from '../../data/localStore';
import { NotesRepo } from '../../data/notesRepo';
import { EditorModel } from './editorModel';

const ME = '01900000-0000-7000-8000-00000000000a';
const INBOX = '01900000-0000-7000-8000-0000000000b1';
let n = 0;
let repo: NotesRepo;
let model: EditorModel;
let noteId: string;

/** Czeka, aż kolejka zapisów edytora dojdzie do bazy. */
const settle = async () => {
  await (model as unknown as { ops: Promise<unknown> }).ops;
  await new Promise((r) => setTimeout(r, 0));
  await (model as unknown as { ops: Promise<unknown> }).ops;
};
const texts = () => model.blocks.map((b) => b.text);
const dbTexts = async () => (await repo.blocks(noteId)).map((b) => b.text);

beforeEach(async () => {
  const db = new AppDb(`editor-${++n}`);
  repo = new NotesRepo(new LocalStore(db, () => ME), () => INBOX, () => {}, () => ME);
  noteId = await repo.createNote('Pierwsza\nDruga\nTrzecia');
  model = new EditorModel(repo, noteId, false);
  await model.load();
});

describe('Cofnij / Ponów', () => {
  it('pisanie w jednym bloku cofa się jednym krokiem; Ponów przywraca', async () => {
    const id = model.blocks[0].id;
    model.input(id, 'Pierwszaa', 9);
    model.input(id, 'Pierwszaab', 10);
    expect(model.canUndo).toBe(true);
    model.undo();
    expect(texts()[0]).toBe('Pierwsza');
    model.redo();
    expect(texts()[0]).toBe('Pierwszaab');
    await settle();
    expect((await dbTexts())[0]).toBe('Pierwszaab');
  });

  it('Enter (podział bloku) i połączenie Backspace cofają się w bazie', async () => {
    const id = model.blocks[1].id;
    model.split(id, 2, 2); // „Dr” | „uga”
    expect(texts()).toEqual(['Pierwsza', 'Dr', 'uga', 'Trzecia']);
    await settle();
    model.undo();
    expect(texts()).toEqual(['Pierwsza', 'Druga', 'Trzecia']);
    await settle();
    expect(await dbTexts()).toEqual(['Pierwsza', 'Druga', 'Trzecia']);
  });

  it('usunięty blok wraca po cofnięciu (z nowym id, na swoim miejscu)', async () => {
    const third = model.blocks[2].id;
    model.backspaceAtStart(third); // łączy „Trzecia” z „Druga”
    await settle();
    expect(await dbTexts()).toEqual(['Pierwsza', 'DrugaTrzecia']);
    model.undo();
    await settle();
    expect(await dbTexts()).toEqual(['Pierwsza', 'Druga', 'Trzecia']);
    model.redo();
    await settle();
    expect(await dbTexts()).toEqual(['Pierwsza', 'DrugaTrzecia']);
  });

  it('nowa zmiana po cofnięciu czyści Ponów', () => {
    const id = model.blocks[0].id;
    model.input(id, 'X', 1);
    model.undo();
    expect(model.canRedo).toBe(true);
    model.toggleChecked(id);
    expect(model.canRedo).toBe(false);
  });
});

describe('przenoszenie bloków i linki', () => {
  it('blok przeniesiony na początek i w dół; kolejność trafia do bazy; Cofnij przywraca', async () => {
    const [a, , c] = model.blocks.map((b) => b.id);
    model.moveBlock(c, null);
    expect(texts()).toEqual(['Trzecia', 'Pierwsza', 'Druga']);
    model.moveBy(a, 1);
    expect(texts()).toEqual(['Trzecia', 'Druga', 'Pierwsza']);
    await settle();
    expect(await dbTexts()).toEqual(['Trzecia', 'Druga', 'Pierwsza']);
    model.undo();
    model.undo();
    await settle();
    expect(await dbTexts()).toEqual(['Pierwsza', 'Druga', 'Trzecia']);
  });

  it('link na zaznaczeniu, zmiana adresu i usunięcie', async () => {
    const id = model.blocks[0].id;
    model.setLink(id, 0, 5, 'https://example.com');
    expect(model.linkAt(id, 2)).toMatchObject({ start: 0, end: 5, href: 'https://example.com' });
    model.setLink(id, 0, 5, 'https://mindspen.com');
    expect(model.blocks[0].marks).toEqual([{ type: 'link', start: 0, end: 5, href: 'https://mindspen.com' }]);
    model.setLink(id, 0, 5, null);
    expect(model.blocks[0].marks).toEqual([]);
    await settle();
    expect((await repo.blocks(noteId))[0].marks).toEqual([]);
  });
});

describe('Ciągły tekst: zaznaczenie przez kilka linii', () => {
  const ids = () => model.blocks.map((b) => b.id);

  it('usunięcie zaznaczenia łączy początek pierwszej i koniec ostatniej linii; Cofnij przywraca', async () => {
    const [a, , c] = ids();
    model.deleteRange({ startId: a, start: 3, endId: c, end: 4 }); // „Pie” + „cia”
    expect(texts()).toEqual(['Piecia']);
    await settle();
    expect(await dbTexts()).toEqual(['Piecia']);
    model.undo();
    expect(texts()).toEqual(['Pierwsza', 'Druga', 'Trzecia']);
    await settle();
    expect(await dbTexts()).toEqual(['Pierwsza', 'Druga', 'Trzecia']);
  });

  it('wpisanie w zaznaczenie przez kilka linii to jeden krok cofania; kopiowanie daje tekst z nowymi liniami', () => {
    const [a, b] = ids();
    expect(model.textOf({ startId: a, start: 5, endId: b, end: 2 })).toBe('sza\nDr');
    model.replaceRange({ startId: a, start: 5, endId: b, end: 2 }, 'X\nY');
    expect(texts()).toEqual(['PierwX', 'Yuga', 'Trzecia']);
    model.undo();
    expect(texts()).toEqual(['Pierwsza', 'Druga', 'Trzecia']);
  });

  it('pogrubienie przez kilka linii; drugi raz zdejmuje', () => {
    const [a, b] = ids();
    const r = { startId: a, start: 5, endId: b, end: 2 };
    model.toggleMarkRange(r, 'bold');
    expect(model.blocks[0].marks).toEqual([{ type: 'bold', start: 5, end: 8 }]);
    expect(model.blocks[1].marks).toEqual([{ type: 'bold', start: 0, end: 2 }]);
    model.toggleMarkRange(r, 'bold');
    expect(model.blocks[0].marks).toEqual([]);
    expect(model.blocks[1].marks).toEqual([]);
  });
});

describe('Bloki (grupy linii)', () => {
  const ids = () => model.blocks.map((b) => b.id);

  it('zaznaczone linie stają się blokiem, który przesuwa się w całości; Enter w nim dziedziczy blok', async () => {
    const [a, b, c] = ids();
    model.toggleGroup({ startId: b, start: 0, endId: c, end: 0 });
    const g = model.blocks[1].groupId;
    expect(g).not.toBeNull();
    expect(model.blocks[2].groupId).toBe(g);
    expect(model.blocks[0].groupId).toBeNull();
    model.moveBy(b, -1);
    expect(texts()).toEqual(['Druga', 'Trzecia', 'Pierwsza']);
    expect(model.unitOf(c)).toEqual([b, c]);
    model.split(c, 7, 7);
    expect(model.blocks[2].groupId).toBe(g);
    // Enter w pustej ostatniej linii bloku wychodzi z bloku
    model.split(model.blocks[2].id, 0, 0);
    expect(model.blocks[2].groupId).toBeNull();
    await settle();
    expect((await repo.blocks(noteId)).map((x) => x.groupId)).toEqual([g, g, null, null]);
    expect(a).toBe(model.blocks[3].id);
  });

  it('użycie w bloku rozdziela cały blok; zaznaczenie zachodzące na blok tworzy nowy blok', () => {
    const [a, b, c] = ids();
    model.toggleGroup({ startId: a, start: 0, endId: c, end: 0 });
    model.split(c, 7, 7); // czwarta linia dziedziczy blok
    const d = model.blocks[3].id;
    expect(model.unitOf(a)).toEqual([a, b, c, d]);
    model.toggleGroup({ startId: c, start: 0, endId: d, end: 0 }); // przycisk „Rozdziel blok”
    expect(model.blocks.map((x) => x.groupId)).toEqual([null, null, null, null]);
    model.toggleGroup({ startId: a, start: 0, endId: b, end: 0 });
    const g1 = model.blocks[0].groupId;
    model.toggleGroup({ startId: b, start: 0, endId: c, end: 1 }); // b z bloku + c spoza → nowy blok b–c
    const [ga, gb, gc, gd] = model.blocks.map((x) => x.groupId);
    expect(ga).toBe(g1);
    expect(gb).toBe(gc);
    expect(gb).not.toBe(g1);
    expect(gd).toBeNull();
    expect(model.unitOf(a)).toEqual([a]);
  });
});

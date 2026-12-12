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

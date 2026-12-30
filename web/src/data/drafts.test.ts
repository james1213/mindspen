import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { saveDelay } from '../core/saveDelay';
import { EditorModel } from '../ui/editor/editorModel';
import { AppDb } from './db';
import { addDraftSource, clearDrafts, recoverDrafts, saveDrafts, stopDrafts } from './drafts';
import { LocalStore } from './localStore';
import { NotesRepo } from './notesRepo';

const ME = '01900000-0000-7000-8000-00000000000a';
const INBOX = '01900000-0000-7000-8000-0000000000b1';
const KEY = `mindspen.unsaved.${ME}.karta`;
let n = 0;
let repo: NotesRepo;
let noteId: string;
let storage: Record<string, string>;

const dbTexts = async () => (await repo.blocks(noteId)).map((b) => b.text);
const leave = (drafts: unknown[], at = Date.now()) => {
  storage[KEY] = JSON.stringify({ at, drafts });
};

beforeEach(async () => {
  // Jak prawdziwe localStorage: klucze są zwykłymi właściwościami obiektu
  storage = Object.create({
    getItem(this: Record<string, string>, k: string) { return this[k] ?? null; },
    setItem(this: Record<string, string>, k: string, v: string) { this[k] = v; },
    removeItem(this: Record<string, string>, k: string) { delete this[k]; },
  }) as Record<string, string>;
  vi.stubGlobal('localStorage', storage);
  const db = new AppDb(`drafts-${++n}`);
  repo = new NotesRepo(new LocalStore(db, () => ME), () => INBOX, () => {}, () => ME);
  noteId = await repo.createNote('Pierwsza\nDruga');
  await recoverDrafts(repo, ME); // start aplikacji tej osoby
});
afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe('zapis w trakcie pisania', () => {
  it('po przerwie, ale nie później niż 2 s od pierwszej zmiany', () => {
    expect(saveDelay(400, 1_000, 1_000)).toBe(400);
    expect(saveDelay(400, 1_000, 2_800)).toBe(200);
    expect(saveDelay(400, 1_000, 9_000)).toBe(0);
  });

  it('pisanie bez przerwy zapisuje się co ok. 2 s', async () => {
    const model = new EditorModel(repo, noteId, false);
    await model.load();
    const saved = vi.spyOn(repo, 'updateText').mockResolvedValue();
    const id = model.blocks[0].id;
    vi.useFakeTimers();
    let text = 'Pierwsza';
    for (let i = 0; i < 50; i++) { // 5 s, klawisz co 100 ms
      text += 'a';
      model.input(id, text, text.length);
      await vi.advanceTimersByTimeAsync(100);
    }
    expect(saved).toHaveBeenCalledTimes(2);
    await vi.advanceTimersByTimeAsync(400);
    expect(saved).toHaveBeenCalledTimes(3);
    expect(saved.mock.lastCall![2]).toBe(text);
  });
});

describe('nagłe wyjście', () => {
  it('kopia powstaje od razu, a po zapisie do bazy znika', async () => {
    const model = new EditorModel(repo, noteId, false);
    await model.load();
    const forget = addDraftSource(model);
    model.input(model.blocks[1].id, 'Druga, dopisane', 15);
    const saving = saveDrafts();
    const keys = Object.keys(storage);
    expect(keys).toHaveLength(1);
    expect(JSON.parse(storage[keys[0]]).drafts).toMatchObject([{ noteId, text: 'Druga, dopisane' }]);
    await saving;
    forget();
    expect(Object.keys(storage)).toEqual([]);
    expect(await dbTexts()).toEqual(['Pierwsza', 'Druga, dopisane']);
  });

  it('bez niezapisanych zmian nic nie robi', async () => {
    const model = new EditorModel(repo, noteId, false);
    await model.load();
    const forget = addDraftSource(model);
    await saveDrafts();
    forget();
    expect(Object.keys(storage)).toEqual([]);
  });

  it('następny start odtwarza tekst i tytuł', async () => {
    const [, second] = await repo.blocks(noteId);
    leave([{ noteId, title: 'Zakupy' }, { noteId, blockId: second.id, text: 'Druga i pół', marks: [] }]);
    await recoverDrafts(repo, ME);
    expect(await dbTexts()).toEqual(['Pierwsza', 'Druga i pół']);
    expect((await repo.note(noteId))?.title).toBe('Zakupy');
    expect(Object.keys(storage)).toEqual([]);
  });

  it('nie nadpisuje notatki zmienionej później i pomija usunięte linie oraz uszkodzoną kopię', async () => {
    const [first] = await repo.blocks(noteId);
    leave([{ noteId, blockId: first.id, text: 'stare', marks: [] }], Date.now() - 60_000);
    storage[`mindspen.unsaved.${ME}.b`] = '{zepsute';
    storage[`mindspen.unsaved.${ME}.c`] = JSON.stringify({ at: Date.now(), drafts: [{ noteId, blockId: 'nie-ma', text: 'x', marks: [] }] });
    storage['mindspen.shortcuts'] = '{}';
    await recoverDrafts(repo, ME);
    expect(await dbTexts()).toEqual(['Pierwsza', 'Druga']);
    expect(Object.keys(storage)).toEqual(['mindspen.shortcuts']);
  });

  it('kopia innej osoby nie trafia do bazy', async () => {
    const [first] = await repo.blocks(noteId);
    storage[`mindspen.unsaved.${INBOX}.x`] = JSON.stringify({ at: Date.now(), drafts: [{ noteId, blockId: first.id, text: 'cudze', marks: [] }] });
    await recoverDrafts(repo, ME);
    expect(await dbTexts()).toEqual(['Pierwsza', 'Druga']);
  });

  it('wylogowanie usuwa kopie i nie robi nowych', async () => {
    leave([]);
    storage['mindspen.unsaved.inna.x'] = '{}';
    clearDrafts(['inna']);
    expect(Object.keys(storage)).toEqual(['mindspen.unsaved.inna.x']);
    clearDrafts();
    expect(Object.keys(storage)).toEqual([]);
    const model = new EditorModel(repo, noteId, false);
    await model.load();
    const forget = addDraftSource(model);
    model.input(model.blocks[0].id, 'po wylogowaniu', 14);
    stopDrafts();
    await saveDrafts();
    forget();
    expect(Object.keys(storage)).toEqual([]);
  });
});

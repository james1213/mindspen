import { beforeEach, describe, expect, it } from 'vitest';
import { AppDb } from '../data/db';
import { LocalStore } from '../data/localStore';
import { NotesRepo } from '../data/notesRepo';
import { ApiError, SyncEngine, type SyncApi } from './syncEngine';

type Json = Record<string, unknown>;
const ME = '01900000-0000-7000-8000-00000000000a';
const INBOX = '01900000-0000-7000-8000-0000000000b1';
const SHARED = '01900000-0000-7000-8000-0000000000b2';

/** Atrapa serwera: przyjmuje zmiany (ostatni zapis wygrywa) i oddaje je w pull; odrzucenia — przez `reject`. */
class FakeServer implements SyncApi {
  records = new Map<string, Json>();
  log: { seq: number; record?: Json; revoked?: Json }[] = [];
  seq = 0;
  pushes: Json[][] = [];
  reject: (change: Json) => string | undefined = () => undefined;
  gone = false;
  blobs = new Map<string, Blob>();
  /** Kolejność zdarzeń: „blob:<sha>” i „push:<entity>” — do sprawdzania, że pliki idą przed rekordami. */
  events: string[] = [];
  tooLarge = new Set<string>();
  /** Wywoływane w trakcie wysyłki — symuluje pisanie użytkownika, gdy żądanie jest w drodze. */
  duringPush: (() => Promise<void>) | undefined;
  /** Zerwane połączenie: `before` — zmiany nie dotarły, `after` — serwer je zapisał, ale odpowiedź przepadła. */
  failNextPush: 'before' | 'after' | undefined;
  /** Wyniki już przetworzonych operacji (powtórzony `opId` niczego nie zmienia). */
  private processed = new Map<string, Json>();

  serverWrite(record: Json) {
    const r: Json = { ...record, seq: ++this.seq };
    this.records.set(r.id as string, r);
    this.log.push({ seq: this.seq, record: r });
  }

  revoke(entity: string, id: string) {
    this.log.push({ seq: ++this.seq, revoked: { entity, id } });
  }

  async hasBlob(sha256: string) {
    return this.blobs.has(sha256);
  }

  async putBlob(sha256: string, data: Blob) {
    if (this.tooLarge.has(sha256)) throw new ApiError(413, 'payload_too_large', 'Too large');
    this.events.push(`blob:${sha256}`);
    this.blobs.set(sha256, data);
  }

  async push(changes: Json[]): Promise<Json[]> {
    this.pushes.push(changes);
    for (const c of changes) this.events.push(`push:${c.entity}`);
    const fail = this.failNextPush;
    this.failNextPush = undefined;
    if (fail === 'before') {
      await this.duringPush?.();
      throw new TypeError('Failed to fetch');
    }
    await this.duringPush?.();
    const results = changes.map((c) => {
      const result = this.processed.get(c.opId as string) ?? this.applyChange(c);
      this.processed.set(c.opId as string, result);
      return result;
    });
    if (fail === 'after') throw new TypeError('Failed to fetch');
    return results;
  }

  private applyChange(c: Json): Json {
    const reason = this.reject(c);
    if (reason) return { opId: c.opId, status: 'rejected', reason };
    const current = this.records.get(c.id as string);
    const patch = c.patch as Json;
    // Reguła 12 z api/README.md: treść zmieniona po wersji bazowej — kopia konfliktowa zamiast nadpisania
    if (current && 'text' in patch && patch.text !== current.text && Number(current.contentVersion ?? 0) > Number(c.baseVersion)) {
      const copyId = `copy-${c.opId}`;
      this.serverWrite({ ...current, id: copyId, text: patch.text, conflictOf: c.id, version: 1, contentVersion: 1 });
      return { opId: c.opId, status: 'conflict', record: current, conflictCopy: this.records.get(copyId) };
    }
    const version = ((current?.version as number) ?? 0) + 1;
    this.serverWrite({
      ...(current ?? { id: c.id, entity: c.entity, createdBy: ME, deleted: false }),
      ...patch,
      version,
      ...(c.entity === 'block' ? { contentVersion: 'text' in patch ? version : current?.contentVersion ?? version } : {}),
      updatedAt: '2026-12-11T10:00:00.000Z',
      updatedBy: ME,
    });
    return { opId: c.opId, status: 'applied', record: this.records.get(c.id as string) };
  }

  /** Ile wpisów w jednej paczce pull. */
  pageSize = Infinity;
  /** Starszy serwer nie zna `countRemaining`. */
  oldServer = false;

  async changes(cursor: number, _notebookId?: string, countRemaining?: boolean) {
    if (this.gone) {
      this.gone = false;
      throw new ApiError(410, 'cursor_expired', 'Gone');
    }
    const all = this.log.filter((e) => e.seq > cursor);
    const page = all.slice(0, this.pageSize);
    const hasMore = page.length < all.length;
    return {
      records: page.filter((e) => e.record).map((e) => e.record!),
      revoked: page.filter((e) => e.revoked).map((e) => e.revoked!),
      cursor: hasMore ? page.at(-1)!.seq : this.seq,
      hasMore,
      ...(countRemaining && !this.oldServer ? { remaining: all.length - page.length } : {}),
    };
  }
}

const meta = (id: string, entity: string, extra: Json): Json => ({
  id, entity, version: 1, createdAt: '2026-12-01T00:00:00.000Z', createdBy: ME, updatedAt: '2026-12-01T00:00:00.000Z',
  updatedBy: ME, deleted: false, ...extra,
});

let n = 0;
let server: FakeServer;
let store: LocalStore;
let repo: NotesRepo;
let engine: SyncEngine;
let db: AppDb;
const localFiles = new Map<string, Blob>();

beforeEach(async () => {
  db = new AppDb(`test-${++n}`);
  server = new FakeServer();
  store = new LocalStore(db, () => ME);
  repo = new NotesRepo(store, () => INBOX, () => {}, () => ME);
  localFiles.clear();
  engine = new SyncEngine(store, server, () => ME, () => INBOX, async (sha) => localFiles.get(sha));
  server.serverWrite(meta(INBOX, 'notebook', { kind: 'inbox', name: 'Skrzynka', icon: null, ownerId: ME }));
  server.serverWrite(meta('m1', 'notebookMember', { notebookId: INBOX, userId: ME, role: 'owner', displayName: 'Ja' }));
  await engine.sync();
});

const blockTexts = async (noteId: string) => (await repo.blocks(noteId)).map((b) => b.text);

const SHA_A = 'a'.repeat(64);
const SHA_T = 'b'.repeat(64);

/** Plik „zaimportowany” jak przez importFile: bajty lokalnie + wpis w kolejce wysyłki. */
async function importFake(sha: string, thumb?: string) {
  localFiles.set(sha, new Blob(['zdjecie']));
  await db.uploads.put({ sha256: sha, addedAt: Date.now() });
  if (thumb) {
    localFiles.set(thumb, new Blob(['mini']));
    await db.uploads.put({ sha256: thumb, addedAt: Date.now() });
  }
  return {
    isImage: true, sha256: sha, mimeType: 'image/jpeg', fileName: 'kot.jpg', size: 7, width: 800, height: 600,
    thumbnailSha256: thumb ?? null,
  };
}

describe('tytuł notatki', () => {
  it('domyślnie pierwsza linijka; własny tytuł na liście, w wyszukiwaniu i na serwerze; wyczyszczony wraca do automatu', async () => {
    const id = await repo.createNote('Mleko\nchleb');
    expect((await repo.list('')).find((i) => i.note.id === id)).toMatchObject({ title: 'Mleko', preview: 'chleb' });
    await repo.setTitle(id, '  Zakupy   na sobotę ');
    expect((await repo.list('')).find((i) => i.note.id === id)).toMatchObject({ title: 'Zakupy na sobotę', preview: 'Mleko · chleb' });
    expect((await repo.list('sobot')).map((i) => i.note.id)).toEqual([id]);
    await engine.sync();
    expect(server.records.get(id)?.title).toBe('Zakupy na sobotę');
    await repo.setTitle(id, '   ');
    expect((await db.notes.get(id))?.title).toBeNull();
    expect((await repo.list('')).find((i) => i.note.id === id)?.title).toBe('Mleko');
    expect(await repo.list('sobot')).toEqual([]);
  });
});

describe('pisanie na jednym urządzeniu przy słabej sieci — bez konfliktów z samym sobą', () => {
  const conflicts = async () => (await db.blocks.toArray()).filter((b) => b.conflictOf);

  for (const fail of ['before', 'after'] as const) {
    const when = fail === 'before' ? 'zmiany nie dotarły' : 'przepadła odpowiedź serwera';

    it(`dopisane w trakcie nieudanej wysyłki (${when})`, async () => {
      const id = await repo.createNote('Mleko');
      const [block] = await repo.blocks(id);
      await engine.sync();
      await repo.updateText(id, block.id, 'Mleko i', []);
      server.failNextPush = fail;
      server.duringPush = async () => {
        server.duringPush = undefined;
        await repo.updateText(id, block.id, 'Mleko i chleb', []);
      };
      await expect(engine.sync()).rejects.toThrow();
      await engine.sync();
      expect(await conflicts()).toEqual([]);
      expect(await blockTexts(id)).toEqual(['Mleko i chleb']);
      expect(server.records.get(block.id)?.text).toBe('Mleko i chleb');
      expect(await db.outbox.count()).toBe(0);
    });

    it(`nowa notatka i dopisane już po nieudanej wysyłce (${when})`, async () => {
      const id = await repo.createNote('Mleko');
      const [block] = await repo.blocks(id);
      server.failNextPush = fail;
      await expect(engine.sync()).rejects.toThrow();
      await repo.updateText(id, block.id, 'Mleko i chleb', []);
      await engine.sync();
      expect(await conflicts()).toEqual([]);
      expect(await blockTexts(id)).toEqual(['Mleko i chleb']);
      expect(server.records.get(block.id)?.text).toBe('Mleko i chleb');
      expect(await db.outbox.count()).toBe(0);
    });
  }

  it.each(['before', 'after'] as const)('prawdziwa zmiana z innego urządzenia nadal daje kopię konfliktową (%s)', async (fail) => {
    const id = await repo.createNote('Mleko');
    const [block] = await repo.blocks(id);
    await engine.sync();
    await repo.updateText(id, block.id, 'Mleko i', []);
    server.failNextPush = fail;
    await expect(engine.sync()).rejects.toThrow();
    const r = server.records.get(block.id)!;
    server.serverWrite({ ...r, text: 'Masło', version: Number(r.version) + 1, contentVersion: Number(r.version) + 1 });
    await repo.updateText(id, block.id, 'Mleko i chleb', []);
    await engine.sync();
    expect(server.records.get(block.id)?.text).toBe('Masło');
    const copies = await conflicts();
    expect(copies.map((b) => b.text)).toEqual(['Mleko i chleb']);
    expect(server.records.get(copies[0].id)?.text).toBe('Mleko i chleb');
    expect(await db.outbox.count()).toBe(0);
  });
});

describe('postęp synchronizacji', () => {
  const run = async (action: () => Promise<void>) => {
    const seen: string[] = [];
    engine.onProgress = (p) => seen.push(`${p.phase} ${p.done}/${p.total}`);
    await action();
    return seen;
  };
  const remote = (count: number) => {
    for (let i = 0; i < count; i++) {
      server.serverWrite(meta(`r${server.seq}`, 'note', { notebookId: INBOX, pinned: false, trashedAt: null, editedAt: '2026-12-01T00:00:00.000Z' }));
    }
  };

  it('wysyłanie: paczki po 500, suma ze wszystkich czekających zmian', async () => {
    const lines = Array.from({ length: 1100 }, (_, i) => `linia ${i}`).join('\n');
    await repo.createNote(lines);
    expect(await run(() => engine.push())).toEqual(['push 0/1101', 'push 500/1101', 'push 1000/1101']);
  });

  it('pobieranie: suma z pierwszej odpowiedzi; jedna paczka — bez licznika', async () => {
    server.pageSize = 10;
    remote(25);
    expect(await run(() => engine.pull())).toEqual(['pull 10/25', 'pull 20/25']);
    remote(3);
    expect(await run(() => engine.pull())).toEqual([]);
  });

  it('starszy serwer bez liczby pozostałych zmian: suma nieznana', async () => {
    server.pageSize = 10;
    server.oldServer = true;
    remote(25);
    expect(await run(() => engine.pull())).toEqual(['pull 10/null', 'pull 20/null']);
  });

  it('pliki liczone osobno', async () => {
    const note = await repo.createNote('zdjęcia');
    await repo.addAttachment(note, null, await importFake(SHA_A, SHA_T));
    expect((await run(() => engine.push())).slice(0, 2)).toEqual(['files 0/2', 'files 1/2']);
  });
});

describe('notatniki i kosz (0.3)', () => {
  it('nowy notatnik: lista ze Skrzynką na początku, rola właściciela, wysyłka bez ownerId', async () => {
    const id = await repo.createNotebook('  Zakupy ');
    const list = await repo.notebooks();
    expect(list.map((n) => [n.name, n.role])).toEqual([['Skrzynka', 'owner'], ['Zakupy', 'owner']]);
    expect(list[1].synced).toBe(false);
    await engine.sync();
    const pushed = server.pushes.flat().find((c) => c.id === id)!;
    expect(pushed.patch).toEqual(expect.objectContaining({ name: 'Zakupy' }));
    expect(pushed.patch).not.toHaveProperty('ownerId');
    expect((await repo.notebooks())[1].synced).toBe(true);
  });

  it('nowa notatka w wybranym notatniku, filtr listy i przeniesienie', async () => {
    const nb = await repo.createNotebook('Dom');
    const inNb = await repo.createNote('W domu', undefined, nb);
    const inInbox = await repo.createNote('W skrzynce');
    expect((await repo.list('', { kind: 'notebook', id: nb })).map((i) => i.note.id)).toEqual([inNb]);
    expect((await repo.list('')).find((i) => i.note.id === inNb)?.notebookName).toBe('Dom');
    await repo.moveNote(inInbox, nb);
    expect((await repo.list('', { kind: 'notebook', id: nb })).map((i) => i.note.id).sort()).toEqual([inNb, inInbox].sort());
  });

  /** Jak prawdziwy serwer: notatka nie może trafić do notatnika, którego jeszcze nie zna. */
  const rejectUnknownNotebooks = () => {
    server.reject = (c) => {
      const nb = (c.patch as Json).notebookId as string | undefined;
      return c.entity === 'note' && nb && nb !== INBOX && !server.records.has(nb) ? 'parent_not_found' : undefined;
    };
  };

  it('nowa, niewysłana notatka przeniesiona do nowego notatnika dociera na serwer', async () => {
    rejectUnknownNotebooks();
    const note = await repo.createNote('Pisana przed chwilą');
    const nb = await repo.moveToNewNotebook(note, '  Przepisy ');
    await repo.setTitle(note, 'Sernik');
    expect((await repo.list('')).find((i) => i.note.id === note)?.notebookName).toBe('Przepisy');
    await engine.sync();
    expect(server.records.get(nb)).toMatchObject({ entity: 'notebook', name: 'Przepisy' });
    expect(server.records.get(note)).toMatchObject({ notebookId: nb, title: 'Sernik' });
    expect((await db.notes.get(note))?.notebookId).toBe(nb);
    expect(await db.outbox.count()).toBe(0);
  });

  it('zmiana zdania przed wysłaniem: liczy się ostatni wybrany notatnik', async () => {
    rejectUnknownNotebooks();
    const old = await repo.createNote('Wysłana');
    await engine.sync();
    await repo.setTitle(old, 'Tytuł'); // zmiana czekająca od przed utworzenia notatników
    const first = await repo.moveToNewNotebook(old, 'Pierwszy');
    const second = await repo.moveToNewNotebook(old, 'Drugi');
    await repo.moveNote(old, first);
    await engine.sync();
    expect(server.records.get(old)).toMatchObject({ notebookId: first, title: 'Tytuł' });

    // Nowy notatnik usunięty, zanim trafił na serwer — notatka wraca do Skrzynki
    await repo.setTitle(old, 'Inny');
    const third = await repo.moveToNewNotebook(old, 'Pomyłka');
    await repo.deleteNotebooks([third]);
    await engine.sync();
    expect(server.records.get(old)).toMatchObject({ notebookId: INBOX, title: 'Inny' });
    expect(server.records.has(third)).toBe(false);
    expect(server.records.has(second)).toBe(true);
  });

  it('usunięcie notatnika najpierw przenosi jego notatki (także z kosza) do Skrzynki', async () => {
    const nb = await repo.createNotebook('Stary');
    const a = await repo.createNote('a', undefined, nb);
    const b = await repo.createNote('b', undefined, nb);
    await engine.sync();
    await repo.renameNotebook(nb, 'Stary 2'); // niewysłana zmiana notatnika PRZED przeniesieniami
    await repo.moveToTrash(b);
    await repo.deleteNotebook(nb);
    expect((await db.notes.get(a))?.notebookId).toBe(INBOX);
    expect((await db.notes.get(b))?.notebookId).toBe(INBOX);
    expect((await repo.notebooks()).map((n) => n.name)).toEqual(['Skrzynka']);
    // usunięcie notatnika jest ostatnim wpisem — serwer odrzuca usunięcie niepustego notatnika
    const order = await db.outbox.orderBy('order').toArray();
    expect(order.at(-1)).toMatchObject({ entity: 'notebook', patch: { deleted: true } });
    await engine.sync();
    expect(server.records.get(nb)?.deleted).toBe(true);
  });

  it('usunięcie notatnika razem z notatkami: trafiają do kosza i dają się przywrócić do Skrzynki', async () => {
    const nb = await repo.createNotebook('Nieudany import');
    const a = await repo.createNote('a', undefined, nb);
    const b = await repo.createNote('b', undefined, nb);
    const other = await repo.createNote('inna');
    await repo.moveToTrash(b);
    await db.notes.update(b, { trashedAt: '2026-12-01T00:00:00.000Z' }); // już była w koszu — data zostaje
    await engine.sync();
    await db.notes.update(b, { trashedAt: '2026-12-01T00:00:00.000Z' });
    await repo.deleteNotebook(nb, true);
    expect((await repo.list('')).map((i) => i.note.id)).toEqual([other]);
    expect((await repo.list('', { kind: 'trash' })).map((i) => i.note.id).sort()).toEqual([a, b].sort());
    expect((await db.notes.get(b))?.trashedAt).toBe('2026-12-01T00:00:00.000Z');
    await engine.sync();
    expect(server.records.get(nb)?.deleted).toBe(true);
    expect(server.records.get(a)).toMatchObject({ notebookId: INBOX, deleted: false });
    expect(server.records.get(a)?.trashedAt).toBeTruthy();
    await repo.restoreFromTrash(a);
    expect((await repo.list('', { kind: 'notebook', id: INBOX })).map((i) => i.note.id).sort()).toEqual([a, other].sort());
  });

  it('kilka notatników naraz: notatki do kosza, usunięcia na końcu kolejki, reszta bez zmian', async () => {
    const [a, b, stays] = [await repo.createNotebook('A'), await repo.createNotebook('B'), await repo.createNotebook('C')];
    const inA = await repo.createNote('w A', undefined, a);
    const inB = await repo.createNote('w B', undefined, b);
    const inC = await repo.createNote('w C', undefined, stays);
    await engine.sync();
    const unsent = await repo.createNotebook('Niewysłany');
    const inUnsent = await repo.createNote('w niewysłanym', undefined, unsent);
    expect([...(await repo.notebookNoteCounts([a, b, unsent])).values()]).toEqual([1, 1, 1]);

    await repo.deleteNotebooks([a, b, unsent], true);
    expect((await repo.notebooks()).map((n) => n.name)).toEqual(['Skrzynka', 'C']);
    expect((await repo.list('')).map((i) => i.note.id)).toEqual([inC]);
    expect((await repo.list('', { kind: 'trash' })).map((i) => i.note.id).sort()).toEqual([inA, inB, inUnsent].sort());
    const order = await db.outbox.orderBy('order').toArray();
    expect(order.slice(-2).map((e) => e.recordId).sort()).toEqual([a, b].sort());
    expect(order.slice(0, -2).some((e) => e.entity === 'notebook')).toBe(false);

    await engine.sync();
    expect([a, b, stays].map((id) => server.records.get(id)?.deleted)).toEqual([true, true, false]);
    expect(server.records.has(unsent)).toBe(false);
    expect([inA, inB, inUnsent].every((id) => server.records.get(id)?.notebookId === INBOX)).toBe(true);
  });

  it('Skrzynki nie da się usunąć także razem z innymi', async () => {
    const a = await repo.createNotebook('A');
    await expect(repo.deleteNotebooks([a, INBOX])).rejects.toThrow();
    expect((await repo.notebooks()).map((n) => n.name)).toContain('A');
  });

  it('duży notatnik: przeniesienie zbiorcze, dopisane do niewysłanych zmian; wyszukiwanie i kosz działają dalej', async () => {
    const nb = await repo.createNotebook('Duży');
    const ids: string[] = [];
    for (let i = 0; i < 30; i++) ids.push(await repo.createNote(`notatka${i}\ntreść`, undefined, nb));
    await engine.sync();
    await repo.setTitle(ids[0], 'Przepisy babci'); // niewysłana zmiana tej samej notatki
    await repo.deleteNotebook(nb);
    const forFirst = await store.pendingFor('note', ids[0]);
    expect(forFirst).toHaveLength(1);
    expect(forFirst[0].patch).toMatchObject({ title: 'Przepisy babci', notebookId: INBOX });
    expect(await db.outbox.count()).toBe(31);
    await engine.sync();
    expect(await db.outbox.count()).toBe(0);
    expect(server.records.get(nb)?.deleted).toBe(true);
    expect(ids.every((id) => server.records.get(id)?.notebookId === INBOX)).toBe(true);
    expect((await repo.list('babci')).map((i) => i.note.id)).toEqual([ids[0]]);
    expect(await blockTexts(ids[7])).toEqual(['notatka7', 'treść']);

    for (const id of ids) await repo.moveToTrash(id);
    expect(await repo.emptyTrash()).toBe(30);
    await engine.sync();
    expect(ids.every((id) => server.records.get(id)?.deleted)).toBe(true);
    expect(await repo.list('babci', { kind: 'trash' })).toEqual([]);
  });

  describe('udostępniona pojedyncza notatka', () => {
    const OTHER = '01900000-0000-7000-8000-00000000000c';
    const NOTE = '01900000-0000-7000-8000-0000000000f1';
    const FOREIGN_INBOX = '01900000-0000-7000-8000-0000000000f0';
    const member = (role: string, extra: Json = {}) => meta('nm1', 'noteMember', { noteId: NOTE, userId: ME, role, displayName: 'Ja', ownerName: 'Anna', ...extra });
    /** Serwer wysyła dostęp, notatkę i jej linię — bez notatnika, do którego nie należę. */
    const shareWithMe = (role: string) => {
      server.serverWrite(member(role));
      server.serverWrite(meta(NOTE, 'note', { notebookId: FOREIGN_INBOX, title: 'Przepis', pinned: false, trashedAt: null, editedAt: '2026-12-01T00:00:00.000Z', createdBy: OTHER }));
      server.serverWrite(meta('nb1', 'block', { noteId: NOTE, position: 'a0', type: 'paragraph', text: 'Mąka', marks: [], contentVersion: 1 }));
    };

    it('widać ją na liście i w „Udostępnionych mi”, a uprawnienia wynikają z roli', async () => {
      const own = await repo.createNote('moja');
      expect(await repo.hasNotesSharedWithMe()).toBe(false);
      shareWithMe('viewer');
      await engine.sync();
      expect((await repo.list('')).map((i) => i.note.id).sort()).toEqual([own, NOTE].sort());
      const [item] = await repo.list('', { kind: 'shared' });
      expect(item).toMatchObject({ title: 'Przepis', sharing: { mine: 'viewer', ownerName: 'Anna' } });
      expect(await repo.hasNotesSharedWithMe()).toBe(true);
      expect((await repo.list('maka')).map((i) => i.note.id)).toEqual([NOTE]);
      expect(await repo.noteAccess(NOTE)).toMatchObject({ edit: false, manage: false, share: false, sharedWithMe: true });

      server.serverWrite(member('editor', { version: 2 }));
      await engine.sync();
      expect(await repo.noteAccess(NOTE)).toMatchObject({ edit: true, manage: false, share: false, sharedWithMe: true });
      expect(await repo.moveManyToTrash([NOTE])).toBe(0); // kosz to sprawa właściciela
      await repo.updateText(NOTE, 'nb1', 'Mąka pszenna', []);
      await engine.sync();
      expect(server.records.get('nb1')?.text).toBe('Mąka pszenna');
      expect(Object.keys((server.pushes.at(-1)!.find((c) => c.entity === 'note')!).patch as Json)).toEqual(['editedAt']);

      // Właściciel wyrzucił ją do kosza: u mnie znika, także z kosza; po przywróceniu wraca
      server.serverWrite({ ...server.records.get(NOTE)!, trashedAt: '2026-12-02T00:00:00.000Z', version: 9 });
      await engine.sync();
      expect((await repo.list('')).map((i) => i.note.id)).toEqual([own]);
      expect(await repo.list('', { kind: 'trash' })).toEqual([]);
      expect(await repo.emptyTrash()).toBe(0);
    });

    it('odebrany dostęp usuwa notatkę razem z niewysłanymi zmianami; ponowny — przywraca', async () => {
      shareWithMe('editor');
      await engine.sync();
      await repo.updateText(NOTE, 'nb1', 'dopisane offline', []);
      server.reject = (c) => (c.id === 'nb1' || c.id === NOTE ? 'forbidden' : undefined);
      server.serverWrite(member('editor', { version: 2, deleted: true }));
      await engine.sync();
      expect(await repo.list('')).toEqual([]);
      expect([await db.blocks.count(), await db.noteMembers.count(), await db.outbox.count()]).toEqual([0, 0, 0]);
      server.reject = () => undefined;
      server.serverWrite(member('viewer', { version: 3 }));
      server.serverWrite({ ...server.records.get(NOTE)! });
      server.serverWrite({ ...server.records.get('nb1')! });
      await engine.sync();
      expect((await repo.list('')).map((i) => i.title)).toEqual(['Przepis']);
      expect(await blockTexts(NOTE)).toEqual(['Mąka']);
    });

    it('gdy widzę ją też przez notatnik, odebranie osobnego dostępu niczego nie usuwa', async () => {
      server.serverWrite(meta(FOREIGN_INBOX, 'notebook', { kind: 'regular', name: 'Rodzina', icon: null, ownerId: OTHER }));
      server.serverWrite(meta('m9', 'notebookMember', { notebookId: FOREIGN_INBOX, userId: ME, role: 'editor', displayName: 'Ja' }));
      shareWithMe('viewer');
      await engine.sync();
      expect(await repo.noteAccess(NOTE)).toMatchObject({ edit: true, manage: true, share: false, sharedWithMe: false });
      expect(await repo.list('', { kind: 'shared' })).toEqual([]);
      server.serverWrite(member('viewer', { version: 2, deleted: true }));
      await engine.sync();
      expect((await repo.list('')).map((i) => i.note.id)).toEqual([NOTE]);
    });

    it('moja notatka pokazuje, komu ją udostępniam', async () => {
      const id = await repo.createNote('Lista');
      await engine.sync();
      for (const [i, name] of ['Bartek', 'Celina'].entries()) {
        server.serverWrite(meta(`x${i}`, 'noteMember', { noteId: id, userId: `u${i}`, role: 'viewer', displayName: name, ownerName: 'Ja' }));
      }
      await engine.sync();
      expect(await repo.noteAccess(id)).toMatchObject({ share: true, sharedWithMe: false, sharing: { people: ['Bartek', 'Celina'] } });
      expect((await repo.list(''))[0].sharing?.mine).toBeUndefined();
      await repo.moveToTrash(id);
      expect((await repo.list('', { kind: 'trash' })).map((i) => i.note.id)).toEqual([id]);
    });
  });

  it('zmiana zrobiona w trakcie wysyłki nie ginie przy zbiorczym zapisie odpowiedzi', async () => {
    const id = await repo.createNote('pierwsza');
    await repo.createNote('druga');
    const [block] = await repo.blocks(id);
    server.duringPush = async () => {
      server.duringPush = undefined;
      await repo.updateText(id, block.id, 'poprawiona', []);
    };
    await engine.sync();
    expect(await blockTexts(id)).toEqual(['poprawiona']);
    expect(server.records.get(block.id)?.text).toBe('poprawiona');
    expect((await repo.list('poprawiona')).map((i) => i.note.id)).toEqual([id]);
  });

  it('notatnik, który nie dotarł na serwer, znika tylko lokalnie', async () => {
    const nb = await repo.createNotebook('Pomyłka');
    const n = await repo.createNote('x', undefined, nb);
    await repo.deleteNotebook(nb);
    expect(await db.outbox.where('[entity+recordId]').equals(['notebook', nb]).count()).toBe(0);
    await engine.sync();
    expect(server.records.has(nb)).toBe(false);
    expect(server.records.get(n)?.notebookId).toBe(INBOX);
  });

  it('kosz: lista od ostatnio usuniętych, trwałe usunięcie, opróżnianie starszych niż 30 dni', async () => {
    const a = await repo.createNote('stara');
    const b = await repo.createNote('świeża');
    await repo.moveToTrash(a);
    await repo.moveToTrash(b);
    await db.notes.update(a, { trashedAt: new Date(Date.now() - 40 * 86_400_000).toISOString() });
    expect((await repo.list('', { kind: 'trash' })).map((i) => i.note.id)).toEqual([b, a]);
    expect(await repo.list('stara')).toEqual([]); // kosz nie jest w zwykłej liście
    expect(await repo.emptyTrash(30)).toBe(1);
    expect((await repo.list('', { kind: 'trash' })).map((i) => i.note.id)).toEqual([b]);
    await repo.deleteForever(b);
    expect(await repo.list('', { kind: 'trash' })).toEqual([]);
    await engine.sync();
    expect(server.records.get(b)?.deleted).toBe(true);
  });

  it('wiele notatek naraz do kosza: tylko wskazane i tylko te, które wolno mi zmieniać', async () => {
    const nbId = '01900000-0000-7000-8000-0000000000e1';
    const foreign = '01900000-0000-7000-8000-0000000000e2';
    server.serverWrite(meta(nbId, 'notebook', { kind: 'regular', name: 'Babcia', icon: null, ownerId: 'inny' }));
    server.serverWrite(meta('m5', 'notebookMember', { notebookId: nbId, userId: ME, role: 'viewer', displayName: 'Ja' }));
    server.serverWrite(meta(foreign, 'note', { notebookId: nbId, pinned: false, trashedAt: null, editedAt: '2026-12-01T00:00:00.000Z' }));
    await engine.sync();
    const a = await repo.createNote('a');
    const b = await repo.createNote('b');
    const stays = await repo.createNote('zostaje');
    expect(await repo.moveManyToTrash([a, b, foreign])).toBe(2);
    expect((await repo.list('')).map((i) => i.note.id).sort()).toEqual([stays, foreign].sort());
    await engine.sync();
    expect([a, b].every((id) => server.records.get(id)?.trashedAt)).toBe(true);
    expect(server.records.get(foreign)?.trashedAt).toBeNull();
  });

  it('w cudzym notatniku z rolą „viewer” notatka jest tylko do czytania i kosz jej nie usuwa', async () => {
    const nbId = '01900000-0000-7000-8000-0000000000f1';
    const noteId = '01900000-0000-7000-8000-0000000000f2';
    server.serverWrite(meta(nbId, 'notebook', { kind: 'regular', name: 'Babcia', icon: null, ownerId: 'inny' }));
    server.serverWrite(meta('m3', 'notebookMember', { notebookId: nbId, userId: ME, role: 'viewer', displayName: 'Ja' }));
    server.serverWrite(meta('m4', 'notebookMember', { notebookId: nbId, userId: 'inny', role: 'owner', displayName: 'Babcia' }));
    server.serverWrite(meta(noteId, 'note', { notebookId: nbId, pinned: false, trashedAt: '2020-01-01T00:00:00.000Z', editedAt: '2020-01-01T00:00:00.000Z' }));
    await engine.pull();
    const nb = (await repo.notebooks()).find((n) => n.notebook.id === nbId)!;
    expect(nb).toMatchObject({ role: 'viewer', shared: true });
    expect(await repo.noteAccess(noteId)).toMatchObject({ edit: false, manage: false, share: false, sharedWithMe: false });
    expect(await repo.emptyTrash(30)).toBe(0);
  });
});

describe('zdjęcia i pliki (api/README.md, rozdział 7)', () => {
  it('pliki trafiają na serwer przed rekordem załącznika; blok wskazuje załącznik', async () => {
    const id = await repo.createNote('Kot');
    const file = await importFake(SHA_A, SHA_T);
    await repo.addAttachment(id, (await repo.blocks(id))[0].id, file);
    await engine.sync();
    const firstAttachment = server.events.indexOf('push:attachment');
    expect(server.events.indexOf(`blob:${SHA_A}`)).toBeLessThan(firstAttachment);
    expect(server.events.indexOf(`blob:${SHA_T}`)).toBeLessThan(firstAttachment);
    expect(await db.uploads.count()).toBe(0);
    const [, img] = await repo.blocks(id);
    expect(img.type).toBe('image');
    expect(server.records.get(img.attachmentId!)).toMatchObject({ sha256: SHA_A, thumbnailSha256: SHA_T, width: 800 });
  });

  it('plik, który serwer już ma, nie jest wysyłany drugi raz', async () => {
    server.blobs.set(SHA_A, new Blob(['juz jest']));
    const id = await repo.createNote('');
    await repo.addAttachment(id, null, await importFake(SHA_A));
    await engine.sync();
    expect(server.events.filter((e) => e.startsWith('blob:'))).toEqual([]);
  });

  it('plik odrzucony jako za duży nie blokuje reszty synchronizacji', async () => {
    server.tooLarge.add(SHA_A);
    const id = await repo.createNote('Notatka z dużym plikiem');
    await repo.addAttachment(id, null, await importFake(SHA_A));
    await engine.sync();
    expect(await db.outbox.count()).toBe(0);
    expect(await db.uploads.count()).toBe(0);
  });

  it('usunięcie bloku zdjęcia usuwa też załącznik; notatka z samym zdjęciem ma tytuł „Zdjęcie”', async () => {
    const id = await repo.createNote('');
    const blockId = '01900000-0000-7000-8000-0000000000e1';
    await repo.addAttachment(id, null, await importFake(SHA_A), blockId);
    expect((await repo.list('')).find((i) => i.note.id === id)?.title).toBe('Zdjęcie');
    expect(await repo.discardIfEmpty(id)).toBe(false); // notatka ze zdjęciem nie jest „pusta”
    const attachmentId = (await db.blocks.get(blockId))!.attachmentId!;
    await repo.deleteAttachmentBlock(id, blockId);
    expect((await db.attachments.get(attachmentId))?.deleted).toBe(true);
    expect(await repo.blocks(id)).toHaveLength(1);
  });
});

describe('synchronizacja klienta (api/README.md, 6.3)', () => {
  it('notatka utworzona offline trafia na serwer: najpierw notatka, potem bloki; outbox pustoszeje', async () => {
    const id = await repo.createNote('Zakupy\n- mleko');
    const outbox = await db.outbox.orderBy('order').toArray();
    expect(outbox.map((e) => [e.entity, e.baseVersion])).toEqual([['note', 0], ['block', 0], ['block', 0]]);
    await engine.sync();
    expect(await db.outbox.count()).toBe(0);
    expect((await db.notes.get(id))?.version).toBe(1);
    const blocks = await repo.blocks(id);
    expect(blocks.map((b) => [b.type, b.text])).toEqual([['paragraph', 'Zakupy'], ['bullet', 'mleko']]);
    expect(server.records.get(blocks[1].id)?.type).toBe('bullet');
  });

  it('kolejne zmiany tego samego rekordu scalają się w jeden wpis outboxa', async () => {
    const id = await repo.createNote('a');
    await engine.sync();
    const [b] = await repo.blocks(id);
    await repo.updateText(id, b.id, 'ab', []);
    await repo.updateText(id, b.id, 'abc', []);
    const entries = await db.outbox.where('[entity+recordId]').equals(['block', b.id]).toArray();
    expect(entries).toHaveLength(1);
    expect(entries[0]).toMatchObject({ baseVersion: 1, patch: { text: 'abc', marks: [] } });
  });

  it('pisanie w trakcie wysyłki: nowa zmiana zostaje na wierzchu i dostaje nową wersję bazową', async () => {
    const id = await repo.createNote('a');
    await engine.sync();
    const [b] = await repo.blocks(id);
    await repo.updateText(id, b.id, 'ab', []);
    server.duringPush = async () => {
      server.duringPush = undefined;
      await repo.updateText(id, b.id, 'abc', []);
    };
    await engine.push();
    expect((await db.blocks.get(b.id))?.text).toBe('abc');
    // druga runda push wysłała już zmianę zrobioną w trakcie
    expect(server.records.get(b.id)?.text).toBe('abc');
    expect(server.pushes.at(-1)?.[0]).toMatchObject({ entity: 'block', baseVersion: 2 });
  });

  it('pull nie nadpisuje niewysłanej zmiany i nie zmienia jej wersji bazowej', async () => {
    const id = await repo.createNote('wspólne');
    await engine.sync();
    const [b] = await repo.blocks(id);
    await repo.updateBlock(id, b.id, { checked: true, type: 'checkbox' });
    server.serverWrite({ ...server.records.get(b.id)!, text: 'zmienione gdzie indziej', version: 2 });
    await engine.pull();
    const local = await db.blocks.get(b.id);
    expect(local).toMatchObject({ text: 'zmienione gdzie indziej', type: 'checkbox', checked: true, version: 2 });
    const [entry] = await db.outbox.where('[entity+recordId]').equals(['block', b.id]).toArray();
    expect(entry.baseVersion).toBe(1);
  });

  it('pull pomija wersję, którą już mamy (np. własną zmianę odesłaną przez serwer)', async () => {
    const id = await repo.createNote('moje');
    await engine.sync();
    const [b] = await repo.blocks(id);
    // Ta sama wersja (atrapa celowo zmienia treść, żeby było widać, że nie została zapisana ponownie)
    server.serverWrite({ ...server.records.get(b.id)!, text: 'ta sama wersja' });
    await engine.pull();
    expect((await db.blocks.get(b.id))?.text).toBe('moje');
    server.serverWrite({ ...server.records.get(b.id)!, text: 'nowsza', version: 2 });
    await engine.pull();
    expect((await db.blocks.get(b.id))?.text).toBe('nowsza');
  });

  it('własny nowy notatnik nie jest pobierany od zera, cudzy udostępniony — tak', async () => {
    const calls: (string | undefined)[] = [];
    const changes = server.changes.bind(server);
    server.changes = async (cursor: number, notebookId?: string) => {
      calls.push(notebookId);
      return changes(cursor);
    };
    const mine = await repo.createNotebook('Import');
    await engine.sync();
    server.serverWrite(meta('m-own', 'notebookMember', { notebookId: mine, userId: ME, role: 'owner', displayName: 'Ja' }));
    await engine.sync();
    expect(calls.filter((c) => c !== undefined)).toEqual([]);
    server.serverWrite(meta('m-shared', 'notebookMember', { notebookId: SHARED, userId: ME, role: 'editor', displayName: 'Ja' }));
    await engine.sync();
    expect(calls.filter((c) => c !== undefined)).toEqual([SHARED]);
  });

  it('odrzucona nowa notatka w cudzym notatniku wraca jako nowa w Skrzynce', async () => {
    const id = await repo.createNote('ważna myśl');
    await store.update('note', id, { notebookId: SHARED });
    server.reject = (c) => (c.entity === 'note' && (c.patch as Json).notebookId === SHARED ? 'forbidden' : undefined);
    await engine.sync();
    expect((await db.notes.get(id))?.notebookId).toBe(INBOX);
    expect(server.records.get(id)?.notebookId).toBe(INBOX);
    expect(await blockTexts(id)).toEqual(['ważna myśl']);
  });

  it('odrzucony nowy blok w notatce bez dostępu trafia do notatki „Odzyskane”', async () => {
    const noteId = '01900000-0000-7000-8000-0000000000c1';
    server.serverWrite(meta(noteId, 'note', { notebookId: SHARED, pinned: false, trashedAt: null, editedAt: '2026-12-01T00:00:00.000Z' }));
    await engine.pull();
    await repo.insertBlockAfter(noteId, null, { id: '01900000-0000-7000-8000-0000000000d1', type: 'paragraph', text: 'mój tekst', marks: [], level: null, indent: 0 });
    server.reject = (c) => (c.entity === 'block' && (c.patch as Json).noteId === noteId ? 'forbidden' : undefined);
    await engine.push();
    server.reject = () => undefined;
    await engine.sync();
    const list = await repo.list('');
    const rescue = list.find((i) => i.title.startsWith('Odzyskane'));
    expect(rescue?.preview).toContain('mój tekst');
  });

  it('blok dopisany offline do notatki usuniętej na innym urządzeniu trafia do „Odzyskane”', async () => {
    const id = await repo.createNote('lista');
    await engine.sync();
    await repo.insertBlockAfter(id, null, { id: '01900000-0000-7000-8000-0000000000d3', type: 'paragraph', text: 'dopisane offline', marks: [], level: null, indent: 0 });
    server.reject = (c) => (c.entity === 'block' && (c.patch as Json).noteId === id ? 'parent_deleted' : undefined);
    await engine.sync();
    const rescue = (await repo.list('')).find((i) => i.title.startsWith('Odzyskane'));
    expect(rescue?.preview).toContain('dopisane offline');
  });

  it('serwer odrzucający każdy blok nie zapętla ratowania', async () => {
    const id = await repo.createNote('');
    await engine.sync();
    await repo.insertBlockAfter(id, null, { id: '01900000-0000-7000-8000-0000000000d2', type: 'paragraph', text: 'x', marks: [], level: null, indent: 0 });
    server.reject = (c) => (c.entity === 'block' ? 'forbidden' : undefined);
    await engine.sync();
    expect(await db.outbox.count()).toBe(0);
    expect(await db.notes.count()).toBe(2); // pierwotna + jedna „Odzyskane”, nie więcej
  });

  it('utrata dostępu (revoked) usuwa notatkę z blokami', async () => {
    const id = await repo.createNote('tajne');
    await engine.sync();
    server.revoke('note', id);
    await engine.pull();
    expect(await db.notes.get(id)).toBeUndefined();
    expect(await repo.blocks(id)).toEqual([]);
  });

  it('usunięte członkostwo kasuje lokalnie cały notatnik', async () => {
    const noteId = '01900000-0000-7000-8000-0000000000c2';
    server.serverWrite(meta(SHARED, 'notebook', { kind: 'regular', name: 'Rodzina', icon: null, ownerId: 'x' }));
    server.serverWrite(meta('m2', 'notebookMember', { notebookId: SHARED, userId: ME, role: 'editor', displayName: 'Ja' }));
    server.serverWrite(meta(noteId, 'note', { notebookId: SHARED, pinned: false, trashedAt: null, editedAt: '2026-12-01T00:00:00.000Z' }));
    await engine.pull();
    expect(await db.notes.get(noteId)).toBeDefined();
    server.serverWrite({ ...server.records.get('m2')!, deleted: true, version: 2 });
    await engine.pull();
    expect(await db.notes.get(noteId)).toBeUndefined();
    expect(await db.notebooks.get(SHARED)).toBeUndefined();
  });

  it('410 (kursor zbyt stary): czyści bazę, ale zachowuje niewysłane zmiany', async () => {
    const synced = await repo.createNote('wysłana');
    await engine.sync();
    const pending = await repo.createNote('jeszcze nie');
    server.records.delete(synced); // serwer „zapomniał” — nie wróci w pełnym pull
    server.log = server.log.filter((e) => e.record?.id !== synced);
    server.gone = true;
    await engine.pull();
    expect(await db.notes.get(synced)).toBeUndefined();
    expect(await db.notes.get(pending)).toBeDefined();
    expect(await db.outbox.count()).toBeGreaterThan(0);
  });

  it('serwer przywrócony z kopii: urządzenie wraca do starszych wersji, a nowsze notatki znikają', async () => {
    const kept = await repo.createNote('Stara treść');
    await engine.sync();
    const backup = [...server.records.values()];

    const block = (await repo.blocks(kept))[0];
    await repo.updateText(kept, block.id, 'Nowsza treść', []);
    const lost = await repo.createNote('Po kopii');
    await engine.sync();

    // Kopia: te same rekordy ze starszymi wersjami i przesuniętymi numerami zmian (deploy/after-restore.sql)
    server.records.clear();
    server.log = [];
    server.seq += 1_000_000_000;
    backup.forEach((r) => server.serverWrite(r));
    server.gone = true;
    await engine.sync();

    expect(await blockTexts(kept)).toEqual(['Stara treść']);
    expect(await db.notes.get(lost)).toBeUndefined();
    expect((await repo.list('')).map((i) => i.title)).toEqual(['Stara treść']);
    expect(await repo.list('nowsza')).toEqual([]);

    // Dalsza praca bez przeszkód
    await repo.updateText(kept, block.id, 'Dopisane później', []);
    await engine.sync();
    expect(server.records.get(block.id)?.text).toBe('Dopisane później');
  });

  it('wyszukiwanie po początkach słów, bez polskich znaków', async () => {
    const a = await repo.createNote('Żółty rower');
    await repo.createNote('Zakupy');
    expect((await repo.list('zolt row')).map((i) => i.note.id)).toEqual([a]);
    expect(await repo.list('xyz')).toEqual([]);
  });

  it('pusta nowa notatka znika bez śladu', async () => {
    const id = await repo.createNote('');
    expect(await repo.discardIfEmpty(id)).toBe(true);
    expect(await db.notes.get(id)).toBeUndefined();
    expect(await db.outbox.count()).toBe(0);
  });
});

import Dexie from 'dexie';
import { uuidv7 } from '../core/ids';
import { words } from '../core/textFold';
import type { AppDb, SearchEntry } from './db';
import { PATCH_FIELDS, withDefaults, type AnyRecord, type EditableEntity, type Entity, type OutboxEntry, type Patch } from './records';

type Json = Record<string, unknown>;

/** Porównanie wartości JSON (do wykrywania, które pola łatki naprawdę coś zmieniają). */
export function jsonEqual(a: unknown, b: unknown): boolean {
  return JSON.stringify(a ?? null) === JSON.stringify(b ?? null);
}

/** Wpis indeksu wyszukiwania dla nowej notatki (własny tytuł) albo bloku; null — nic do indeksowania. */
function searchEntry(r: Json): SearchEntry | null {
  if (r.deleted) return null;
  if (r.entity === 'note') {
    const title = String(r.title ?? '').trim();
    return title ? { blockId: `title:${r.id}`, noteId: r.id as string, words: words(title) } : null;
  }
  if (r.entity === 'block') {
    const text = String(r.text ?? '');
    return text.trim() ? { blockId: r.id as string, noteId: r.noteId as string, words: words(text) } : null;
  }
  return null;
}

function pick(record: Json, fields: readonly string[]): Patch {
  const out: Patch = {};
  for (const f of fields) if (f in record) out[f] = record[f];
  return out;
}

/**
 * Lokalny magazyn rekordów: odczyt/zapis dowolnej encji oraz zapis zmian użytkownika razem
 * z kolejką wychodzącą (outbox) — api/README.md, rozdział 6.3. Odpowiednik LocalStore.kt.
 */
export class LocalStore {
  constructor(
    readonly db: AppDb,
    private readonly userId: () => string,
    private readonly clock: () => number = Date.now,
  ) {}

  private readonly blockListeners = new Set<(noteId: string | null) => void>();

  /**
   * Powiadomienia o zmianie linii notatki (np. dla podglądów na liście); `null` — mogło zmienić się wszystko.
   * Woła od razu i jeszcze raz po zatwierdzeniu transakcji, żeby odczyt zrobiony w jej trakcie nie został w pamięci.
   */
  onBlocksChanged(listener: (noteId: string | null) => void): () => void {
    this.blockListeners.add(listener);
    return () => this.blockListeners.delete(listener);
  }

  blocksChanged(noteId: string | null): void {
    if (this.blockListeners.size === 0) return;
    const fire = () => this.blockListeners.forEach((l) => l(noteId));
    fire();
    Dexie.currentTransaction?.on('complete', fire);
  }

  now(): string {
    return new Date(this.clock()).toISOString();
  }

  /** Wszystkie zmiany idą w jednej transakcji na wszystkich tabelach (zagnieżdżone wywołania ją współdzielą). */
  tx<T>(fn: () => Promise<T>): Promise<T> {
    return this.db.transaction('rw', this.db.syncTables, fn);
  }

  // ------------------------------------------------------------------ dostęp ogólny

  async get(entity: Entity, id: string): Promise<Json | undefined> {
    return this.db.table_(entity).get(id);
  }

  async put(record: Json): Promise<void> {
    const entity = record.entity as Entity;
    const full = withDefaults(record) as unknown as Json;
    await this.db.table_(entity).put(full);
    if (entity === 'note') {
      // Własny tytuł też jest w wyszukiwaniu (osobny wpis indeksu dla notatki)
      const title = String(full.title ?? '').trim();
      if (!full.deleted && title) await this.db.search.put({ blockId: `title:${full.id}`, noteId: full.id as string, words: words(title) });
      else await this.db.search.delete(`title:${full.id}`);
    }
    if (entity === 'block') {
      this.blocksChanged(full.noteId as string);
      const text = String(full.text ?? '');
      if (!full.deleted && text.trim().length > 0) {
        await this.db.search.put({ blockId: full.id as string, noteId: full.noteId as string, words: words(text) });
      } else {
        await this.db.search.delete(full.id as string);
      }
    }
  }

  /**
   * Wiele rekordów naraz (bez outboxa): jeden zapis zbiorczy na tabelę zamiast kilku na rekord.
   * Każdy rekord może wystąpić na liście tylko raz.
   */
  async putMany(records: Json[]): Promise<void> {
    if (records.length === 0) return;
    const rows = new Map<Entity, Json[]>();
    const search: SearchEntry[] = [];
    const unsearch: string[] = [];
    const noteIds = new Set<string>();
    for (const r of records) {
      const full = withDefaults(r) as unknown as Json;
      const entity = full.entity as Entity;
      if (!rows.has(entity)) rows.set(entity, []);
      rows.get(entity)!.push(full);
      if (entity === 'block') noteIds.add(full.noteId as string);
      const entry = searchEntry(full);
      if (entry) search.push(entry);
      else if (entity === 'block') unsearch.push(full.id as string);
      else if (entity === 'note') unsearch.push(`title:${full.id}`);
    }
    await this.tx(async () => {
      for (const [entity, list] of rows) await this.db.table_(entity).bulkPut(list);
      for (const noteId of noteIds) this.blocksChanged(noteId);
      if (search.length > 0) await this.db.search.bulkPut(search);
      if (unsearch.length > 0) await this.db.search.bulkDelete(unsearch);
    });
  }

  async delete(entity: Entity, id: string): Promise<void> {
    if (entity === 'block') this.blocksChanged(((await this.db.blocks.get(id))?.noteId) ?? null);
    await this.db.table_(entity).delete(id);
    if (entity === 'block') await this.db.search.delete(id);
    if (entity === 'note') await this.db.search.delete(`title:${id}`);
    await this.db.outbox.where('[entity+recordId]').equals([entity, id]).delete();
  }

  /** Usuwa notatkę lokalnie razem z blokami i załącznikami (np. po utracie dostępu). */
  async deleteNoteLocally(noteId: string): Promise<void> {
    await this.tx(async () => {
      const blocks = await this.db.blocks.where('[noteId+position]').between([noteId, ''], [noteId, '￿']).primaryKeys();
      for (const id of blocks) await this.delete('block', id);
      for (const id of await this.db.attachments.where('noteId').equals(noteId).primaryKeys()) {
        await this.delete('attachment', id);
      }
      for (const id of await this.db.noteMembers.where('noteId').equals(noteId).primaryKeys()) await this.delete('noteMember', id);
      await this.delete('note', noteId);
    });
  }

  /** Usuwa lokalnie cały notatnik (np. po usunięciu członkostwa). */
  async deleteNotebookLocally(notebookId: string): Promise<void> {
    await this.tx(async () => {
      for (const id of await this.db.notes.where('notebookId').equals(notebookId).primaryKeys()) {
        await this.deleteNoteLocally(id);
      }
      await this.delete('notebook', notebookId);
    });
  }

  // ------------------------------------------------------------------ zmiany użytkownika

  /** Tworzy rekord lokalnie i dodaje go do outboxa (baseVersion = 0). */
  async create<T extends AnyRecord>(entity: EditableEntity, fields: Json): Promise<T> {
    return this.tx(async () => {
      const now = this.now();
      const me = this.userId();
      const record = withDefaults<T>({
        entity, version: 0, seq: 0, createdAt: now, createdBy: me, updatedAt: now, updatedBy: me, deleted: false,
        ...fields,
      }) as unknown as Json;
      await this.put(record);
      const allowed = PATCH_FIELDS[entity].filter((f) => f !== 'deleted');
      await this.enqueue(entity, record.id as string, 0, pick(record, allowed));
      return record as unknown as T;
    });
  }

  /**
   * Wiele nowych rekordów naraz (import): jeden zapis zbiorczy na tabelę, indeks wyszukiwania i outbox
   * w jednej transakcji — wielokrotnie szybciej niż `create` po kolei. Rekordy muszą być nowe (bez wpisów w outboxie).
   */
  async createMany(items: { entity: EditableEntity; fields: Json }[]): Promise<void> {
    if (items.length === 0) return;
    await this.tx(async () => {
      const now = this.now();
      const me = this.userId();
      const rows = new Map<Entity, Json[]>();
      const search: SearchEntry[] = [];
      const outbox: OutboxEntry[] = [];
      const last = await this.db.outbox.orderBy('order').last();
      let order = Math.max((last?.order ?? 0) + 1, this.clock() * 1000);
      for (const { entity, fields } of items) {
        const record = withDefaults({
          entity, version: 0, seq: 0, createdAt: now, createdBy: me, updatedAt: now, updatedBy: me, deleted: false,
          ...fields,
        }) as unknown as Json;
        if (!rows.has(entity)) rows.set(entity, []);
        rows.get(entity)!.push(record);
        const entry = searchEntry(record);
        if (entry) search.push(entry);
        outbox.push({
          opId: uuidv7(this.clock()), entity, recordId: record.id as string, baseVersion: 0,
          patch: pick(record, PATCH_FIELDS[entity].filter((f) => f !== 'deleted')), inFlight: 0, order: order++,
        });
      }
      for (const [entity, list] of rows) await this.db.table_(entity).bulkPut(list);
      for (const noteId of new Set((rows.get('block') ?? []).map((b) => b.noteId as string))) this.blocksChanged(noteId);
      await this.db.search.bulkPut(search);
      await this.db.outbox.bulkPut(outbox);
    });
  }

  /**
   * Zmienia rekord lokalnie i scala zmianę z niewysłanym wpisem outboxa tego rekordu.
   * `separate` — osobny wpis na końcu kolejki (gdy kolejność względem innych zmian ma znaczenie,
   * np. usunięcie notatnika dopiero po przeniesieniu jego notatek).
   */
  async update(
    entity: EditableEntity, id: string, patch: Patch, separate = false,
  ): Promise<Json | undefined> {
    return this.tx(async () => {
      const current = await this.get(entity, id);
      if (!current) return undefined;
      const changed: Patch = {};
      for (const [k, v] of Object.entries(patch)) if (!jsonEqual(current[k], v)) changed[k] = v;
      if (Object.keys(changed).length === 0) return current;
      // Kontrakt: `text` i `marks` zawsze razem, jeśli zmieniło się którekolwiek z nich
      if (entity === 'block' && ('text' in changed || 'marks' in changed)) {
        changed.text = 'text' in patch ? patch.text : current.text;
        changed.marks = 'marks' in patch ? patch.marks : current.marks;
      }
      const updated = { ...current, ...changed, updatedAt: this.now(), updatedBy: this.userId() };
      await this.put(updated);
      await this.enqueue(entity, id, Number(current.version ?? 0), changed, separate);
      return updated;
    });
  }

  /**
   * Ta sama zmiana w wielu notatkach (przeniesienie zawartości notatnika, opróżnienie kosza): wynik jak `update`
   * po kolei, ale z zapisem zbiorczym.
   */
  async updateNotes(ids: string[], patch: Patch): Promise<void> {
    if (ids.length === 0) return;
    await this.tx(async () => {
      const now = this.now();
      const me = this.userId();
      const pendingById = new Map<string, OutboxEntry>();
      for (const e of await this.pendingForMany(ids.map((id) => ({ entity: 'note', id })))) {
        if (e.inFlight === 0) pendingById.set(e.recordId, e); // kilka wpisów — liczy się ostatni
      }
      const last = await this.db.outbox.orderBy('order').last();
      let order = Math.max((last?.order ?? 0) + 1, this.clock() * 1000);
      const rows: Json[] = [];
      const outbox: OutboxEntry[] = [];
      for (const note of await this.db.notes.bulkGet(ids)) {
        if (!note) continue;
        const current = note as unknown as Json;
        const changed: Patch = {};
        for (const [k, v] of Object.entries(patch)) if (!jsonEqual(current[k], v)) changed[k] = v;
        if (Object.keys(changed).length === 0) continue;
        rows.push({ ...current, ...changed, updatedAt: now, updatedBy: me });
        const entry = pendingById.get(note.id);
        outbox.push(entry ? { ...entry, patch: { ...entry.patch, ...changed } } : {
          opId: uuidv7(this.clock()), entity: 'note', recordId: note.id, baseVersion: note.version, patch: changed,
          inFlight: 0, order: order++,
        });
      }
      await this.putMany(rows);
      await this.db.outbox.bulkPut(outbox);
    });
  }

  /**
   * Ponowne utworzenie rekordu odrzuconego przez serwer (np. w notatniku bez uprawnień):
   * nakłada `overrides` i wysyła całość jeszcze raz jako nowy rekord.
   */
  async requeueCreate(entity: EditableEntity, id: string, overrides: Patch): Promise<boolean> {
    return this.tx(async () => {
      const current = await this.get(entity, id);
      if (!current) return false;
      const updated = { ...current, ...overrides, version: 0, seq: 0 };
      await this.put(updated);
      await this.db.outbox.where('[entity+recordId]').equals([entity, id]).delete();
      const allowed = PATCH_FIELDS[entity].filter((f) => f !== 'deleted');
      await this.enqueue(entity, id, 0, pick(updated, allowed));
      return true;
    });
  }

  /** Wpisy outboxa rekordu, których serwer jeszcze nie potwierdził, w kolejności. */
  async pendingFor(entity: Entity, id: string): Promise<OutboxEntry[]> {
    const all = await this.db.outbox.where('[entity+recordId]').equals([entity, id]).toArray();
    return all.sort((a, b) => a.order - b.order);
  }

  /** Wpisy outboxa wielu rekordów naraz, w kolejności. */
  async pendingForMany(records: { entity: Entity; id: string }[]): Promise<OutboxEntry[]> {
    if (records.length === 0 || (await this.db.outbox.count()) === 0) return [];
    const all = await this.db.outbox.where('[entity+recordId]').anyOf(records.map((r) => [r.entity, r.id])).toArray();
    return all.sort((a, b) => a.order - b.order);
  }

  private async enqueue(entity: Entity, recordId: string, baseVersion: number, patch: Patch, separate = false): Promise<void> {
    // Do ostatniego wpisu — zmiana doklejona do wcześniejszego zostałaby przykryta przez późniejszy
    const pending = separate ? undefined : (await this.pendingFor(entity, recordId)).filter((e) => e.inFlight === 0).at(-1);
    if (pending) {
      await this.db.outbox.put({ ...pending, patch: { ...pending.patch, ...patch } });
      return;
    }
    const last = await this.db.outbox.orderBy('order').last();
    await this.db.outbox.put({
      opId: uuidv7(this.clock()),
      entity,
      recordId,
      baseVersion,
      patch,
      inFlight: 0,
      // Kolejność FIFO odporna na przestawienie zegara: zawsze większa niż ostatni wpis
      order: Math.max((last?.order ?? 0) + 1, this.clock() * 1000),
    });
  }
}

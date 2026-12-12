import { uuidv7 } from '../core/ids';
import { words } from '../core/textFold';
import type { AppDb } from './db';
import { PATCH_FIELDS, withDefaults, type AnyRecord, type Entity, type OutboxEntry, type Patch } from './records';

type Json = Record<string, unknown>;

/** Porównanie wartości JSON (do wykrywania, które pola łatki naprawdę coś zmieniają). */
export function jsonEqual(a: unknown, b: unknown): boolean {
  return JSON.stringify(a ?? null) === JSON.stringify(b ?? null);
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
      const text = String(full.text ?? '');
      if (!full.deleted && text.trim().length > 0) {
        await this.db.search.put({ blockId: full.id as string, noteId: full.noteId as string, words: words(text) });
      } else {
        await this.db.search.delete(full.id as string);
      }
    }
  }

  async delete(entity: Entity, id: string): Promise<void> {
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
  async create<T extends AnyRecord>(entity: Exclude<Entity, 'notebookMember'>, fields: Json): Promise<T> {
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
   * Zmienia rekord lokalnie i scala zmianę z niewysłanym wpisem outboxa tego rekordu.
   * `separate` — osobny wpis na końcu kolejki (gdy kolejność względem innych zmian ma znaczenie,
   * np. usunięcie notatnika dopiero po przeniesieniu jego notatek).
   */
  async update(
    entity: Exclude<Entity, 'notebookMember'>, id: string, patch: Patch, separate = false,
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
   * Ponowne utworzenie rekordu odrzuconego przez serwer (np. w notatniku bez uprawnień):
   * nakłada `overrides` i wysyła całość jeszcze raz jako nowy rekord.
   */
  async requeueCreate(entity: Exclude<Entity, 'notebookMember'>, id: string, overrides: Patch): Promise<boolean> {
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

  /** Niewysłane (i niewysyłane właśnie) wpisy outboxa dla rekordu, w kolejności. */
  async pendingFor(entity: Entity, id: string): Promise<OutboxEntry[]> {
    const all = await this.db.outbox.where('[entity+recordId]').equals([entity, id]).toArray();
    return all.sort((a, b) => a.order - b.order);
  }

  private async enqueue(entity: Entity, recordId: string, baseVersion: number, patch: Patch, separate = false): Promise<void> {
    const pending = separate ? undefined : (await this.pendingFor(entity, recordId)).find((e) => e.inFlight === 0);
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

import { keyBetween } from '../core/fractionalIndex';
import { uuidv7 } from '../core/ids';
import type { LocalStore } from '../data/localStore';
import type { Entity, OutboxEntry } from '../data/records';

type Json = Record<string, unknown>;

/** Błąd HTTP z serwera (Problem Details). */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly code: string | undefined,
    message: string,
  ) {
    super(message);
  }
}

/** Dostęp do serwera potrzebny synchronizacji (w testach — atrapa). */
export interface SyncApi {
  push(changes: Json[]): Promise<Json[]>;
  /** Czy serwer ma plik i czy wolno nam go czytać (HEAD /blobs/{sha256}). */
  hasBlob(sha256: string): Promise<boolean>;
  putBlob(sha256: string, data: Blob): Promise<void>;
  /** `countRemaining` — policz też zmiany pozostałe po tej paczce (starszy serwer pomija `remaining`). */
  changes(cursor: number, notebookId?: string, countRemaining?: boolean): Promise<{
    records: Json[]; revoked?: Json[]; cursor: number; hasMore: boolean; remaining?: number;
  }>;
}

/** Postęp synchronizacji: wysyłanie plików, wysyłanie zmian, pobieranie. `total` = null — nieznany (starszy serwer). */
export interface SyncProgress {
  phase: 'files' | 'push' | 'pull';
  done: number;
  total: number | null;
}

export const CURSOR = 'cursor';
const BATCH = 500;
const RESCUABLE = new Set(['forbidden', 'parent_not_found', 'parent_deleted']);

/**
 * Synchronizacja po stronie klienta — api/README.md, rozdziały 6.1–6.3 (odpowiednik SyncEngine.kt):
 * wysyłka outboxa (push), pobranie zmian (pull), nakładanie niewysłanych zmian na stan z serwera.
 * Wywołujący dba o to, żeby naraz działała tylko jedna synchronizacja (patrz scheduler.ts).
 */
export class SyncEngine {
  /** Notatki „Odzyskane” utworzone w bieżącej wysyłce. */
  private readonly rescueNotes = new Set<string>();

  /** Powiadomienia o postępie (ustawia SyncScheduler). */
  onProgress: (progress: SyncProgress) => void = () => {};

  constructor(
    private readonly store: LocalStore,
    private readonly api: SyncApi,
    private readonly myUserId: () => string | undefined,
    private readonly myInbox: () => string | undefined,
    /** Bajty pliku z pamięci przeglądarki (do wysyłki). */
    private readonly readFile: (sha256: string) => Promise<Blob | undefined> = async () => undefined,
  ) {}

  private get db() {
    return this.store.db;
  }

  async sync(): Promise<void> {
    await this.push();
    await this.pull();
    if ((await this.db.outbox.count()) > 0) await this.push(); // zmiany zrobione w trakcie pobierania
  }

  // ------------------------------------------------------------------ push

  async push(): Promise<void> {
    this.rescueNotes.clear();
    let sent = 0;
    for (;;) {
      // Pliki przed rekordami: załącznik nie może trafić na serwer przed swoimi bajtami
      await this.uploadPending();
      // Odczyt paczki i oznaczenie „wysłane” w jednej transakcji: zmiana zapisana w międzyczasie
      // nie może dokleić się do wpisu, który już jest wysyłany (zginęłaby po odpowiedzi serwera).
      // Po błędzie sieci albo zamknięciu karty oznaczenie zostaje: nie wiadomo, czy serwer zapisał zmianę,
      // więc wpis idzie jeszcze raz bez zmian (ten sam opId — serwer nie powtórzy zmiany), a dalsze pisanie tworzy nowy
      const batch = await this.db.transaction('rw', this.db.outbox, async () => {
        const entries = firstPerRecord(await this.db.outbox.orderBy('order').limit(BATCH).toArray());
        await this.db.outbox.bulkUpdate(entries.map((e) => ({ key: e.opId, changes: { inFlight: 1 as const } })));
        return entries;
      });
      if (batch.length === 0) return;
      // Suma liczona od nowa przy każdej paczce — w trakcie wysyłki mogą dojść kolejne zmiany
      this.onProgress({ phase: 'push', done: sent, total: sent + (await this.db.outbox.count()) });
      const results = await this.api.push(batch.map(toChange));
      await this.store.tx(async () => {
        const rescued: string[] = [];
        const rest = await this.applyAccepted(batch, results);
        for (const i of rest) await this.applyResult(batch[i], results[i], rescued);
        if (rescued.length > 0) await this.createRescueNote(rescued);
      });
      sent += batch.length;
    }
  }

  /** Wysyła pliki dodane na tym urządzeniu (api/README.md, rozdział 7: HEAD, a gdy brak — PUT). */
  async uploadPending(): Promise<void> {
    const uploads = await this.db.uploads.toArray();
    for (const [i, u] of uploads.entries()) {
      this.onProgress({ phase: 'files', done: i, total: uploads.length });
      const data = await this.readFile(u.sha256);
      if (!data) {
        console.warn(`Brak lokalnej kopii pliku ${u.sha256} — nie da się go wysłać`);
      } else if (!(await this.api.hasBlob(u.sha256))) {
        try {
          await this.api.putBlob(u.sha256, data);
        } catch (e) {
          // Plik za duży albo uszkodzony — ponawianie nic nie da; reszta synchronizacji musi iść dalej
          if (!(e instanceof ApiError) || (e.status !== 413 && e.code !== 'hash_mismatch')) throw e;
          console.warn(`Serwer nie przyjął pliku ${u.sha256}: ${e.code ?? e.status}`);
        }
      }
      await this.db.uploads.delete(u.sha256);
    }
  }

  /**
   * Zwykły przypadek — zmiana przyjęta, rekord bez innych niewysłanych zmian — zapisany zbiorczo.
   * Zwraca indeksy pozostałych wyników (odrzucenia, konflikty, dalsze zmiany tego samego rekordu).
   */
  private async applyAccepted(batch: OutboxEntry[], results: Json[]): Promise<number[]> {
    const pending = new Map<string, number>();
    for (const e of await this.store.pendingForMany(batch.map((b) => ({ entity: b.entity, id: b.recordId })))) {
      const key = `${e.entity}:${e.recordId}`;
      pending.set(key, (pending.get(key) ?? 0) + 1);
    }
    const accepted: number[] = [];
    const rest: number[] = [];
    batch.forEach((e, i) => {
      const r = results[i];
      const simple = r.status === 'applied' && r.record && !r.conflictCopy && pending.get(`${e.entity}:${e.recordId}`) === 1;
      (simple ? accepted : rest).push(i);
    });
    await this.db.outbox.bulkDelete(accepted.map((i) => batch[i].opId));
    await this.store.putMany(accepted.map((i) => results[i].record as Json));
    return rest;
  }

  private async applyResult(entry: OutboxEntry, result: Json, rescued: string[]): Promise<void> {
    await this.db.outbox.delete(entry.opId);
    const record = result.record as Json | undefined;
    const copy = result.conflictCopy as Json | undefined;
    const typedSince = copy ? await this.takeUnsentText(entry.recordId) : undefined;
    if (record) {
      await this.applyServerRecord(record, true);
    } else if (result.status === 'rejected') {
      const reason = result.reason as string | undefined;
      console.warn(`Serwer odrzucił ${entry.entity} ${entry.recordId}: ${reason}`);
      if (entry.baseVersion === 0) await this.rescueRejectedCreate(entry, reason, rescued);
    }
    if (copy) await this.applyServerRecord(copy, false);
    if (copy && typedSince) await this.store.update('block', copy.id as string, typedSince);
  }

  /**
   * Po konflikcie tekst dopisany od czasu wysyłki należy do kopii konfliktowej (to dalszy ciąg tej samej wersji);
   * wysłany do oryginału nadpisałby cudzy tekst. Wyjmuje go z niewysłanych zmian bloku.
   */
  private async takeUnsentText(blockId: string): Promise<Json | undefined> {
    let taken: Json | undefined;
    for (const e of await this.store.pendingFor('block', blockId)) {
      if (e.inFlight === 1 || !('text' in e.patch)) continue;
      const { text, marks, ...rest } = e.patch;
      taken = { text, marks };
      if (Object.keys(rest).length > 0) await this.db.outbox.put({ ...e, patch: rest });
      else await this.db.outbox.delete(e.opId);
    }
    return taken;
  }

  /**
   * Nowy rekord odrzucony przez serwer nie może po prostu zniknąć — to czyjś tekst:
   * notatka wraca jako nowa w Skrzynce; blok bez miejsca trafia do notatki „Odzyskane”.
   */
  private async rescueRejectedCreate(entry: OutboxEntry, reason: string | undefined, rescued: string[]) {
    const inbox = this.myInbox();
    if (!inbox || !reason || !RESCUABLE.has(reason)) return this.removeLocal(entry.entity, entry.recordId);
    if (entry.entity === 'note') {
      const note = await this.store.get('note', entry.recordId);
      if (!note || note.notebookId === inbox) return this.removeLocal('note', entry.recordId); // bez zapętlenia
      await this.store.requeueCreate('note', entry.recordId, { notebookId: inbox });
      return;
    }
    if (entry.entity === 'block') {
      const block = await this.store.get('block', entry.recordId);
      const noteId = block?.noteId as string | undefined;
      const noteRequeued = noteId !== undefined && (await this.store.pendingFor('note', noteId)).some((e) => e.baseVersion === 0);
      if (noteId !== undefined && this.rescueNotes.has(noteId)) {
        // Serwer nie przyjął nawet bloku notatki „Odzyskane” — nie tworzymy kolejnych w nieskończoność
        await this.store.delete('block', entry.recordId);
      } else if (noteRequeued) {
        await this.store.requeueCreate('block', entry.recordId, {});
      } else {
        const text = String(block?.text ?? '');
        if (text.trim()) rescued.push(text);
        await this.store.delete('block', entry.recordId);
      }
      return;
    }
    await this.removeLocal(entry.entity, entry.recordId);
  }

  private async createRescueNote(lines: string[]) {
    const inbox = this.myInbox();
    if (!inbox) return;
    const noteId = uuidv7();
    this.rescueNotes.add(noteId);
    await this.store.create('note', { id: noteId, notebookId: inbox, editedAt: this.store.now() });
    let position: string | null = null;
    for (const text of ['Odzyskane — serwer nie przyjął tych zmian', ...lines]) {
      position = keyBetween(position, null);
      await this.store.create('block', { id: uuidv7(), noteId, position, text });
    }
  }

  // ------------------------------------------------------------------ pull

  async pull(): Promise<void> {
    let cursor = Number((await this.db.meta.get(CURSOR))?.value ?? 0);
    const initial = cursor === 0;
    const newMemberships = new Set<string>();
    const progress = this.pullProgress();
    for (;;) {
      let page;
      try {
        page = await this.api.changes(cursor, undefined, progress.first);
      } catch (e) {
        if (!(e instanceof ApiError) || e.status !== 410) throw e;
        await this.resetLocal(); // kursor zbyt stary — synchronizacja od zera
        cursor = 0;
        continue;
      }
      await this.store.tx(async () => {
        let content: Json[] = [];
        for (const rec of page.records) {
          if (rec.entity !== 'notebookMember' && rec.entity !== 'noteMember') {
            content.push(rec);
            continue;
          }
          // Zmiana członkostwa może usunąć lokalnie cały notatnik albo notatkę — kolejność względem reszty ma znaczenie
          await this.applyPulled(content);
          content = [];
          // Nowe członkostwo w cudzym notatniku — trzeba pobrać jego dotychczasową zawartość. Własny, nowo utworzony
          // notatnik (rola owner) mamy w całości lokalnie, więc pobieranie go od zera tylko by spowalniało
          if (!initial && this.isMyLiveMembership(rec) && rec.role !== 'owner' && !(await this.db.members.get(rec.id as string))) {
            newMemberships.add(rec.notebookId as string);
          }
          await this.applyServerRecord(rec, false);
        }
        await this.applyPulled(content);
        for (const rv of page.revoked ?? []) await this.removeLocal(rv.entity as Entity, rv.id as string);
        cursor = page.cursor;
        await this.db.meta.put({ key: CURSOR, value: String(cursor) });
      });
      progress.page(page);
      if (!page.hasMore) break;
    }
    for (const notebookId of newMemberships) await this.backfill(notebookId);
  }

  /** Licznik pobierania: w pierwszym żądaniu prosi serwer o liczbę pozostałych zmian, dalej dodaje kolejne paczki. */
  private pullProgress() {
    let done = 0;
    let total: number | null = null;
    const counter = {
      first: true as true | undefined,
      page: (p: { records: Json[]; revoked?: Json[]; hasMore: boolean; remaining?: number }) => {
        done += p.records.length + (p.revoked?.length ?? 0);
        if (counter.first && p.remaining !== undefined) total = done + p.remaining;
        counter.first = undefined;
        if (total !== null) total = Math.max(total, done + (p.hasMore ? 1 : 0)); // doszły zmiany w trakcie pobierania
        if (p.hasMore) this.onProgress({ phase: 'pull', done, total });
      },
    };
    return counter;
  }

  /** Nowe członkostwo: pobieramy dotychczasową zawartość udostępnionego notatnika. */
  private async backfill(notebookId: string) {
    let cursor = 0;
    const progress = this.pullProgress();
    for (;;) {
      const page = await this.api.changes(cursor, notebookId, progress.first);
      await this.store.tx(async () => {
        await this.applyPulled(page.records);
      });
      progress.page(page);
      cursor = page.cursor;
      if (!page.hasMore) break;
    }
  }

  // ------------------------------------------------------------------ stan lokalny

  /**
   * Rekordy z pull (bez zmian członkostwa) jednym zapisem zbiorczym. Wersje, które już tu są (np. własna zmiana
   * odesłana przez serwer albo linie przeniesionej notatki), pomija; rekordy z niewysłanymi zmianami idą po kolei.
   */
  private async applyPulled(records: Json[]): Promise<void> {
    if (records.length === 0) return;
    const key = (r: Json) => `${r.entity}:${r.id}`;
    const latest = new Map<string, Json>(); // ten sam rekord dwa razy — liczy się ostatni stan
    for (const r of records) latest.set(key(r), r);
    const pending = new Set(
      (await this.store.pendingForMany([...latest.values()].map((r) => ({ entity: r.entity as Entity, id: r.id as string }))))
        .map((e) => `${e.entity}:${e.recordId}`),
    );
    const byEntity = new Map<Entity, Json[]>();
    for (const [k, r] of latest) {
      if (pending.has(k) || r.entity === 'notebookMember') await this.applyServerRecord(r, false);
      else if (byEntity.has(r.entity as Entity)) byEntity.get(r.entity as Entity)!.push(r);
      else byEntity.set(r.entity as Entity, [r]);
    }
    const fresh: Json[] = [];
    for (const [entity, list] of byEntity) {
      const local = await this.db.table_(entity).bulkGet(list.map((r) => r.id as string));
      list.forEach((r, i) => {
        if (!local[i] || Number(local[i].version) < Number(r.version)) fresh.push(r);
      });
    }
    await this.store.putMany(fresh);
  }

  /**
   * Zapisuje stan z serwera i nakłada na niego niewysłane zmiany tego rekordu.
   * Po odpowiedzi na push (`rebase`) niewysłane zmiany dostają nową wersję bazową;
   * po pull — nie (serwer musi wiedzieć, że powstały na starszej wersji).
   */
  private async applyServerRecord(record: Json, rebase: boolean) {
    const entity = record.entity as Entity;
    const id = record.id as string;
    if (entity === 'notebookMember' && record.userId === this.myUserId() && record.deleted === true) {
      await this.store.deleteNotebookLocally(record.notebookId as string);
      await this.store.delete(entity, id);
      return;
    }
    if (entity === 'noteMember' && record.userId === this.myUserId() && record.deleted === true) {
      // Odebrano mi dostęp do notatki — znika stąd, chyba że widzę ją przez notatnik
      await this.store.delete(entity, id);
      const note = await this.store.get('note', record.noteId as string);
      if (note && !(await this.db.notebooks.get(note.notebookId as string))) await this.store.deleteNoteLocally(record.noteId as string);
      return;
    }
    const pending = await this.store.pendingFor(entity, id);
    if (!rebase && pending.length === 0) {
      // Ta wersja już tu jest (np. własna zmiana, którą serwer odesłał w pull) — bez ponownego zapisu
      const local = await this.store.get(entity, id);
      if (local && Number(local.version) >= Number(record.version)) return;
    }
    const merged = pending.reduce<Json>((acc, e) => ({ ...acc, ...e.patch }), record);
    await this.store.put(merged);
    if (rebase && pending.length > 0) {
      const version = Number(record.version);
      await this.db.outbox.bulkUpdate(pending.map((e) => ({ key: e.opId, changes: { baseVersion: version } })));
    }
  }

  private async removeLocal(entity: Entity, id: string) {
    if (entity === 'note') await this.store.deleteNoteLocally(id);
    else await this.store.delete(entity, id);
  }

  private isMyLiveMembership(r: Json) {
    return r.entity === 'notebookMember' && r.userId === this.myUserId() && r.deleted !== true;
  }

  /** Czyści lokalne dane poza rekordami z niewysłanymi zmianami (po 410 — kursor zbyt stary). */
  private async resetLocal() {
    await this.store.tx(async () => {
      const keep = new Set((await this.db.outbox.toArray()).map((e) => `${e.entity}:${e.recordId}`));
      const entities: Entity[] = ['notebook', 'notebookMember', 'note', 'block', 'tag', 'noteTag', 'attachment', 'noteMember'];
      for (const entity of entities) {
        const table = this.db.table_(entity);
        const ids = (await table.toCollection().primaryKeys()).filter((id) => !keep.has(`${entity}:${id}`));
        await table.bulkDelete(ids);
        if (entity === 'block') await this.db.search.bulkDelete(ids);
      }
      await this.db.meta.put({ key: CURSOR, value: '0' });
      this.store.blocksChanged(null);
    });
  }
}

/**
 * Początek kolejki do pierwszego powtórzonego rekordu. Druga zmiana tego samego rekordu musi poczekać na odpowiedź
 * na pierwszą, bo dopiero z niej zna swoją wersję bazową — razem serwer uznałby ją za konflikt z innym urządzeniem.
 */
function firstPerRecord(entries: OutboxEntry[]): OutboxEntry[] {
  const seen = new Set<string>();
  const end = entries.findIndex((e) => {
    const key = `${e.entity}:${e.recordId}`;
    return seen.has(key) || !seen.add(key);
  });
  return end < 0 ? entries : entries.slice(0, end);
}

function toChange(e: OutboxEntry): Json {
  return { opId: e.opId, entity: e.entity, id: e.recordId, baseVersion: e.baseVersion, patch: e.patch };
}

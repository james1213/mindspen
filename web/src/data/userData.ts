import Dexie from 'dexie';
import { AppDb } from './db';
import { clearDrafts } from './drafts';
import type { User } from '../api/client';
import type { Entity } from './records';

/*
 * Dane na urządzeniu należą do jednej osoby. Każda ma osobną bazę (nazwa z jej identyfikatorem), a karta przez całe
 * swoje życie używa jednej bazy — zmiana osoby to zawsze ponowne wczytanie strony (auth/session.ts). Dzięki temu
 * spóźniona synchronizacja albo druga karta nie mają jak dopisać czyichś notatek do bazy kogoś innego.
 *
 * Po wylogowaniu baza znika. Po wygaśnięciu sesji zostają w niej tylko zmiany, których serwer jeszcze nie ma — czekają
 * na zalogowanie tej samej osoby, a gdy zaloguje się ktoś inny, też są usuwane.
 */

const PREFIX = 'mindspen-';
/** Wspólna baza sprzed wersji 0.9.10 — mogły się w niej wymieszać dane kilku osób. */
const OLD_DB = 'mindspen';
/** Czyje niewysłane zmiany czekają po wygaśnięciu sesji: `{ id, count }`. */
const UNSENT_KEY = 'mindspen.unsent';
const ENTITIES: Entity[] = ['notebook', 'notebookMember', 'note', 'block', 'tag', 'noteTag', 'attachment', 'noteMember'];

/** Baza tej osoby. Bez zalogowanej osoby — baza, której nikt nie otwiera. */
export const userDbName = (userId: string | undefined) => PREFIX + (userId ?? 'nobody');

export interface Unsent {
  id: string;
  count: number;
}

export function waitingUnsent(): Unsent | null {
  try {
    return JSON.parse(localStorage.getItem(UNSENT_KEY) ?? 'null') as Unsent | null;
  } catch {
    return null;
  }
}

/** Wylogowanie: usuwa wszystko. Gdy inna karta trzyma bazę otwartą, nie czeka na nią bez końca (dokończy `sweep`). */
export async function deleteUserData(db: AppDb): Promise<void> {
  await Promise.race([
    db.delete().catch((e) => console.warn('Nie udało się usunąć bazy', e)),
    new Promise((r) => setTimeout(r, 3_000)),
  ]);
}

const markUnsent = (userId: string, count: number) =>
  localStorage.setItem(UNSENT_KEY, JSON.stringify({ id: userId, count } satisfies Unsent));

/**
 * Pierwszy krok po wygaśnięciu sesji, jeszcze przed usunięciem wpisu o zalogowanej osobie: bez tego znaku inna karta
 * uznałaby bazę za niczyją i skasowała ją (`sweep`) razem z niewysłanymi zmianami.
 */
export const protectUnsent = (userId: string) => markUnsent(userId, 0);

/** Wygaśnięcie sesji: usuwa wszystko, co jest już na serwerze. Bezpieczne do powtórzenia. */
export async function keepOnlyUnsent(db: AppDb, userId: string): Promise<void> {
  const count = await trimToUnsent(db);
  if (count > 0) {
    markUnsent(userId, count);
    return db.close();
  }
  if (waitingUnsent()?.id === userId) localStorage.removeItem(UNSENT_KEY);
  await deleteUserData(db);
}

/**
 * Start strony, przed pokazaniem czegokolwiek: przejmuje niewysłane zmiany ze starej wspólnej bazy i sprząta dane
 * wszystkich poza zalogowaną osobą (`storedUserId` — kto jest zalogowany w tej chwili).
 */
export async function prepareUserData(db: AppDb, user: User | undefined, storedUserId: () => string | undefined) {
  if (user) {
    if ((await Dexie.getDatabaseNames()).includes(OLD_DB)) await adoptOldDb(db, user);
    localStorage.removeItem(UNSENT_KEY);
  } else {
    // Karta zamknięta w trakcie sprzątania po wygaśnięciu sesji — kończymy za nią
    const waiting = waitingUnsent();
    if (waiting) await keepOnlyUnsent(new AppDb(userDbName(waiting.id)), waiting.id);
  }
  // W tle: usuwanie bazy czeka, aż zamkną ją inne karty
  void sweep(storedUserId).catch((e) => console.warn('Sprzątanie danych nieudane', e));
}

async function sweep(storedUserId: () => string | undefined) {
  const keep = () => [storedUserId(), waitingUnsent()?.id].filter((id) => id !== undefined);
  clearDrafts(keep());
  for (const name of await Dexie.getDatabaseNames()) {
    if (name !== OLD_DB && !name.startsWith(PREFIX)) continue;
    if (!keep().some((id) => userDbName(id) === name)) await Dexie.delete(name);
  }
}

/**
 * Ze starej bazy bierze niewysłane zmiany i Skrzynkę (żeby dało się pisać, zanim wróci sieć); reszta — już tylko
 * właściwe dane — przyjdzie z serwera od nowa.
 */
async function adoptOldDb(db: AppDb, user: User) {
  const old = new AppDb(OLD_DB);
  try {
    const rows = await old.transaction('r', old.tables, () => readUnsent(old));
    const inbox = await old.notebooks.get(user.inboxNotebookId);
    const membership = await old.members.where('notebookId').equals(user.inboxNotebookId).filter((m) => m.userId === user.id).toArray();
    await db.transaction('rw', db.tables, async () => {
      for (const [table, list] of rows) await db.table(table).bulkPut(list);
      if (inbox) await db.notebooks.put(inbox);
      await db.members.bulkPut(membership);
    });
  } finally {
    old.close();
  }
}

/**
 * Zostawia w bazie rekordy z niewysłanymi zmianami i pliki czekające na wysyłkę; resztę usuwa razem z kursorem, więc
 * następna synchronizacja pobierze wszystko od nowa. Zwraca liczbę niewysłanych zmian.
 */
export async function trimToUnsent(db: AppDb): Promise<number> {
  return db.transaction('rw', db.tables, async () => {
    const rows = await readUnsent(db);
    // Wyczyszczenie całych tabel trwa chwilę, a kasowanie dziesiątek tysięcy wierszy po kolei — kilkadziesiąt sekund
    for (const table of db.tables) await table.clear();
    for (const [table, list] of rows) await db.table(table).bulkPut(list);
    return rows.get('outbox')!.length;
  });
}

/** Wiersze (według tabel), bez których przepadłyby niewysłane zmiany. */
async function readUnsent(db: AppDb): Promise<Map<string, unknown[]>> {
  const rows = new Map<string, unknown[]>();
  const present = <T>(list: (T | undefined)[]) => list.filter((r) => r !== undefined);
  const outbox = await db.outbox.toArray();
  rows.set('outbox', outbox);
  const ids = (entity: Entity) => [...new Set(outbox.filter((e) => e.entity === entity).map((e) => e.recordId))];
  for (const entity of ENTITIES) {
    const table = db.table_(entity);
    rows.set(table.name, present(await table.bulkGet(ids(entity))));
  }
  // Indeks wyszukiwania: linie pod swoim id, tytuły notatek pod „title:<id>”
  rows.set('search', present(await db.search.bulkGet([...ids('block'), ...ids('note').map((id) => `title:${id}`)])));
  const attachments = await db.attachments.bulkGet(ids('attachment'));
  const shas = [...new Set(attachments.flatMap((a) => (a ? [a.sha256, a.thumbnailSha256] : [])).filter((s) => s !== null))];
  const uploads = present(await db.uploads.bulkGet(shas));
  rows.set('uploads', uploads);
  rows.set('files', present(await db.files.bulkGet(uploads.map((u) => u.sha256))));
  return rows;
}

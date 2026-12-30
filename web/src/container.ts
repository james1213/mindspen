import { eraseMyData } from './api/account';
import { syncApi, tokens, withLock } from './api/client';
import { readUser, Session } from './auth/session';
import { AppDb } from './data/db';
import { clearDrafts, recoverDrafts, saveDrafts, stopDrafts } from './data/drafts';
import { LocalStore } from './data/localStore';
import { NotesRepo, TRASH_DAYS } from './data/notesRepo';
import { deleteUserData, keepOnlyUnsent, prepareUserData, protectUnsent, userDbName } from './data/userData';
import { SyncScheduler } from './sync/scheduler';
import { SyncSocket } from './sync/socket';
import { SyncEngine } from './sync/syncEngine';

/** Połączenie wszystkich części aplikacji (odpowiednik AppContainer.kt). */
export const session = new Session();
const me = () => session.user;

/** Baza osoby zalogowanej w chwili wczytania strony — ta karta nigdy nie otworzy innej (patrz data/userData.ts). */
const owner = me()?.id;
export const db = new AppDb(userDbName(owner));
db.on('versionchange', (e) => {
  if (e.newVersion) return;
  // Inna karta usuwa bazę (wylogowanie): zwalniamy ją i nie otwieramy ponownie
  db.close();
  session.leave();
  return false;
});
export const store = new LocalStore(db, () => me()?.id ?? 'unknown');
const engine = new SyncEngine(store, syncApi, () => me()?.id, () => me()?.inboxNotebookId,
  (sha) => db.files.get(sha).then((f) => f?.data));
/** Trwa usuwanie wszystkich danych — synchronizacja czeka, żeby niczego nie wysłać z powrotem. */
let erasing = false;
export const scheduler = new SyncScheduler(engine, () => session.current.status === 'loggedIn' && session.isCurrent && !erasing, () => {
  // Po synchronizacji: notatki dłużej niż 30 dni w koszu znikają na zawsze
  void repo.emptyTrash(TRASH_DAYS).catch((e) => console.warn('Czyszczenie kosza nieudane', e));
});
export const repo = new NotesRepo(store, () => me()?.inboxNotebookId, () => scheduler.request(), () => me()?.id);
const socket = new SyncSocket(tokens, (initial) => scheduler.request(initial ? 0 : 300));

session.closeData = async (keepUnsent) => {
  socket.stop();
  scheduler.stop();
  if (keepUnsent && owner) {
    protectUnsent(owner);
    await saveDrafts().catch((e) => console.error('Zapis nieudany', e));
    stopDrafts();
    await withLock('mindspen-data', () => keepOnlyUnsent(db, owner));
  } else {
    stopDrafts();
    clearDrafts();
    await deleteUserData(db);
  }
};

/** Usuwa wszystkie notatki i notatniki tej osoby z serwera i z tego urządzenia (razem z niewysłanymi zmianami). */
export async function eraseEverything(password: string): Promise<void> {
  erasing = true;
  try {
    await eraseMyData(password);
  } catch (e) {
    erasing = false;
    scheduler.request(0);
    throw e;
  }
  await session.startOver();
}

/** Start strony: najpierw porządek w danych (nic cudzego nie może się pokazać), potem notatki albo logowanie. */
export async function startApp(): Promise<void> {
  try {
    await withLock('mindspen-data', () => prepareUserData(db, me(), () => readUser()?.id));
    if (owner) await recoverDrafts(repo, owner);
    else db.close();
  } catch (e) {
    console.error('Przygotowanie danych nieudane', e);
  }
  await session.start();
}

let running = false;
session.subscribe(() => {
  const loggedIn = session.current.status === 'loggedIn';
  if (loggedIn && !running) {
    running = true;
    scheduler.start();
    socket.start();
  } else if (!loggedIn && running) {
    running = false;
    scheduler.stop();
    socket.stop();
  }
});

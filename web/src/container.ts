import { syncApi, tokens } from './api/client';
import { Session } from './auth/session';
import { AppDb } from './data/db';
import { clearDrafts } from './data/drafts';
import { LocalStore } from './data/localStore';
import { NotesRepo, TRASH_DAYS } from './data/notesRepo';
import { SyncScheduler } from './sync/scheduler';
import { SyncSocket } from './sync/socket';
import { SyncEngine } from './sync/syncEngine';

/** Połączenie wszystkich części aplikacji (odpowiednik AppContainer.kt). */
export const session = new Session();
const me = () => session.user;

export const db = new AppDb();
export const store = new LocalStore(db, () => me()?.id ?? 'unknown');
const engine = new SyncEngine(store, syncApi, () => me()?.id, () => me()?.inboxNotebookId,
  (sha) => db.files.get(sha).then((f) => f?.data));
export const scheduler = new SyncScheduler(engine, () => session.current.status === 'loggedIn', () => {
  // Po synchronizacji: notatki dłużej niż 30 dni w koszu znikają na zawsze
  void repo.emptyTrash(TRASH_DAYS).catch((e) => console.warn('Czyszczenie kosza nieudane', e));
});
export const repo = new NotesRepo(store, () => me()?.inboxNotebookId, () => scheduler.request(), () => me()?.id);
const socket = new SyncSocket(tokens, (initial) => scheduler.request(initial ? 0 : 300));

session.wipeLocalData = async () => {
  socket.stop();
  scheduler.stop();
  clearDrafts();
  await db.transaction('rw', db.syncTables, () => Promise.all(db.syncTables.map((t) => t.clear())));
  await db.files.clear();
};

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

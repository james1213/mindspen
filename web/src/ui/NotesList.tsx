import { useLiveQuery } from 'dexie-react-hooks';
import { useState, useSyncExternalStore } from 'react';
import { db, repo, scheduler, session } from '../container';
import { CloudOffIcon, LogoutIcon, PinIcon, PlusIcon, SearchIcon, SyncIcon } from './icons';
import { navigate } from './router';

interface Props {
  selectedId: string | null;
  onOpen: (noteId: string) => void;
  onNew: () => void;
}

const time = new Intl.DateTimeFormat('pl-PL', { hour: '2-digit', minute: '2-digit' });
const dayMonth = new Intl.DateTimeFormat('pl-PL', { day: 'numeric', month: 'short' });
const full = new Intl.DateTimeFormat('pl-PL', { day: 'numeric', month: 'short', year: 'numeric' });

function shortDate(iso: string): string {
  const d = new Date(iso);
  const now = new Date();
  if (d.toDateString() === now.toDateString()) return time.format(d);
  return d.getFullYear() === now.getFullYear() ? dayMonth.format(d) : full.format(d);
}

/** Lista notatek z wyszukiwaniem, przyciskiem „Nowa notatka” i stanem synchronizacji. */
export function NotesList({ selectedId, onOpen, onNew }: Props) {
  const [query, setQuery] = useState('');
  const items = useLiveQuery(() => repo.list(query), [query]);

  return (
    <nav className="sidebar" aria-label="Notatki">
      <div className="sidebar-top">
        <div className="search">
          <SearchIcon size={18} />
          <input type="search" placeholder="Szukaj" aria-label="Szukaj w notatkach" value={query}
            onChange={(e) => setQuery(e.target.value)} />
        </div>
        <button type="button" className="primary new-note only-wide" onClick={onNew} title="Nowa notatka (Ctrl+Alt+N)">
          <PlusIcon size={18} /> Nowa notatka
        </button>
      </div>
      <ul className="note-list">
        {items?.map(({ note, title, preview }) => (
          <li key={note.id}>
            <button type="button" className={`note-item${note.id === selectedId ? ' selected' : ''}`}
              onClick={() => onOpen(note.id)}>
              <span className="note-title">
                {note.pinned && <span className="pin" title="Przypięta"><PinIcon size={14} /></span>}
                {title || <span className="untitled">Bez tytułu</span>}
              </span>
              <span className="note-meta">
                <span className="note-date">{shortDate(note.editedAt)}</span>
                {preview && <span className="note-preview">{preview}</span>}
              </span>
            </button>
          </li>
        ))}
        {items && items.length === 0 && (
          <li className="empty-list">{query ? 'Nic nie znaleziono.' : 'Nie masz jeszcze notatek. Zacznij od „Nowa notatka”.'}</li>
        )}
      </ul>
      <Footer />
      <button type="button" className="fab only-narrow" onClick={onNew} aria-label="Nowa notatka">
        <PlusIcon size={28} />
      </button>
    </nav>
  );
}

function Footer() {
  const status = useSyncExternalStore(scheduler.subscribe, scheduler.getSnapshot);
  const unsent = useLiveQuery(() => db.outbox.count(), []) ?? 0;
  const user = session.user;

  const logout = async () => {
    await scheduler.now().catch(() => {});
    const left = await db.outbox.count();
    const ok = left === 0 ||
      confirm(`${left} zmian nie zostało jeszcze wysłanych na serwer i po wylogowaniu przepadną. Wylogować mimo to?`);
    if (!ok) return;
    navigate('/', true);
    await session.logout();
  };

  return (
    <footer className="sidebar-footer">
      <span className={`sync-status ${status}`}>
        {status === 'syncing' && <><SyncIcon size={14} /> Synchronizuję…</>}
        {status === 'offline' && <><CloudOffIcon size={14} /> Offline{unsent > 0 ? ' — zmiany wyślą się później' : ''}</>}
        {status === 'idle' && (unsent > 0 ? 'Zapisuję…' : 'Zapisane')}
      </span>
      <span className="user">
        {user?.displayName}
        <button type="button" className="icon-button" onClick={logout} title="Wyloguj" aria-label="Wyloguj">
          <LogoutIcon size={16} />
        </button>
      </span>
    </footer>
  );
}

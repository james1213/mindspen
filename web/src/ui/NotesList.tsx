import { useLiveQuery } from 'dexie-react-hooks';
import { memo, useCallback, useEffect, useRef, useState, useSyncExternalStore } from 'react';
import { API_BASE } from '../api/client';
import { db, repo, scheduler, session } from '../container';
import { APP_VERSION } from '../version';
import type { NoteFilter, NoteListItem, NotebookItem } from '../data/notesRepo';
import { importState } from '../import/importState';
import { DeleteNotebookDialog, InvitesDialog, NameDialog, ShareDialog } from './FamilyDialogs';
import {
  ChevronDownIcon, CloudOffIcon, ImportIcon, InboxIcon, LogoutIcon, MailIcon, MoreIcon, NotebookIcon, PaletteIcon, PinIcon, PlusIcon, SearchIcon,
  SyncIcon, TrashIcon, UsersIcon,
} from './icons';
import { Menu, Modal } from './Modal';
import { ImportDialog } from './ImportDialog';
import { SendProgress, worthShowingProgress } from './SendProgress';
import { ThemeDialog } from './ThemeDialog';
import { navigate } from './router';

interface Props {
  filter: NoteFilter;
  onFilter: (filter: NoteFilter) => void;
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

type Dialog =
  | { kind: 'create' } | { kind: 'rename'; item: NotebookItem } | { kind: 'share'; item: NotebookItem }
  | { kind: 'delete'; item: NotebookItem } | { kind: 'emptyTrash' } | { kind: 'invites' } | { kind: 'theme' } | { kind: 'import' };

/** Lista notatek z wyborem notatnika, wyszukiwaniem, przyciskiem „Nowa notatka” i stanem synchronizacji. */
export function NotesList({ filter, onFilter, selectedId, onOpen, onNew }: Props) {
  const [query, setQuery] = useState('');
  const [dialog, setDialog] = useState<Dialog | null>(null);
  // Podczas importu lista stoi (ostatni stan) — przeliczanie po każdej paczce spowalniało import
  const importing = useSyncExternalStore(importState.subscribe, importState.get);
  const lastItems = useRef<NoteListItem[] | undefined>(undefined);
  const items = useLiveQuery(async () => {
    if (importing && lastItems.current) return lastItems.current;
    return (lastItems.current = await repo.list(query, filter));
  }, [query, filter, importing]);
  const notebooks = useLiveQuery(() => repo.notebooks(), []);
  const current = filter.kind === 'notebook' ? notebooks?.find((n) => n.notebook.id === filter.id) : undefined;
  const trash = filter.kind === 'trash';

  // Notatnik usunięty (albo odebrany dostęp) — wracamy do wszystkich notatek. Tylko gdy był na liście i zniknął:
  // świeżo utworzony notatnik pojawia się na liście chwilę po przełączeniu filtra.
  const seen = useRef<Set<string> | null>(null);
  useEffect(() => {
    if (!notebooks) return;
    const ids = new Set(notebooks.map((n) => n.notebook.id));
    // Pierwsze wczytanie: zapamiętany filtr wskazuje notatnik, którego już nie ma
    const gone = seen.current === null || seen.current.has(filter.kind === 'notebook' ? filter.id : '');
    if (filter.kind === 'notebook' && !ids.has(filter.id) && gone) onFilter({ kind: 'all' });
    seen.current = ids;
  }, [filter, notebooks, onFilter]);

  const close = useCallback(() => setDialog(null), []);
  const emptyText = query ? 'Nic nie znaleziono.'
    : trash ? 'Kosz jest pusty. Notatki trafiają tu po usunięciu i znikają po 30 dniach.'
      : 'Nie ma tu jeszcze notatek. Zacznij od „Nowa notatka”.';

  return (
    <nav className="sidebar" aria-label="Notatki">
      <div className="sidebar-top">
        <div className="notebook-bar">
          <NotebookPicker filter={filter} notebooks={notebooks ?? []} onFilter={onFilter}
            onCreate={() => setDialog({ kind: 'create' })} />
          {current && current.notebook.kind !== 'inbox' && (
            <NotebookActions item={current} onDialog={setDialog} />
          )}
          {trash && (items?.length ?? 0) > 0 && (
            <button type="button" className="text-button" onClick={() => setDialog({ kind: 'emptyTrash' })}>Opróżnij kosz</button>
          )}
        </div>
        <div className="search">
          <SearchIcon size={18} />
          <input type="search" placeholder={trash ? 'Szukaj w koszu' : 'Szukaj'} aria-label="Szukaj w notatkach"
            value={query} onChange={(e) => setQuery(e.target.value)} />
        </div>
        {!trash && current?.role !== 'viewer' && (
          <button type="button" className="primary new-note only-wide" onClick={onNew} title="Nowa notatka (Ctrl+Alt+N)">
            <PlusIcon size={18} /> Nowa notatka
          </button>
        )}
      </div>
      <ul className="note-list">
        {items?.map((item) => (
          <NoteRow key={item.note.id} item={item} selected={item.note.id === selectedId} trash={trash} onOpen={onOpen} />
        ))}
        {items && items.length === 0 && <li className="empty-list">{emptyText}</li>}
      </ul>
      <Footer onInvites={() => setDialog({ kind: 'invites' })} onTheme={() => setDialog({ kind: 'theme' })}
        onImport={() => setDialog({ kind: 'import' })} />
      {!trash && current?.role !== 'viewer' && (
        <button type="button" className="fab only-narrow" onClick={onNew} aria-label="Nowa notatka">
          <PlusIcon size={28} />
        </button>
      )}
      {dialog?.kind === 'create' && (
        <NameDialog title="Nowy notatnik" onClose={close}
          onSave={async (name) => onFilter({ kind: 'notebook', id: await repo.createNotebook(name) })} />
      )}
      {dialog?.kind === 'rename' && (
        <NameDialog title="Zmień nazwę notatnika" initial={dialog.item.name} onClose={close}
          onSave={(name) => repo.renameNotebook(dialog.item.notebook.id, name)} />
      )}
      {dialog?.kind === 'share' && <ShareDialog item={dialog.item} onClose={close} />}
      {dialog?.kind === 'delete' && (
        <DeleteNotebookDialog item={dialog.item} onClose={close} onDone={() => onFilter({ kind: 'all' })} />
      )}
      {dialog?.kind === 'emptyTrash' && (
        <EmptyTrashDialog onClose={close} />
      )}
      {dialog?.kind === 'invites' && <InvitesDialog onClose={close} />}
      {dialog?.kind === 'theme' && <ThemeDialog onClose={close} />}
      {dialog?.kind === 'import' && (
        <ImportDialog onClose={close} onDone={(id) => {
          close();
          onFilter(id ? { kind: 'notebook', id } : { kind: 'all' });
        }} />
      )}
    </nav>
  );
}

function EmptyTrashDialog({ onClose }: { onClose: () => void }) {
  const [phase, setPhase] = useState<'ask' | 'working' | 'sending'>('ask');
  const confirm = async () => {
    setPhase('working');
    try {
      await repo.emptyTrash();
      if (await worthShowingProgress()) setPhase('sending');
      else onClose();
    } catch (e) {
      console.error('Opróżnianie kosza nieudane', e);
      setPhase('ask');
    }
  };
  if (phase === 'sending') {
    return (
      <Modal title="Opróżnianie kosza" onClose={onClose}>
        <SendProgress label="Kosz jest pusty. Usuwam notatki z serwera…" onClose={onClose} />
      </Modal>
    );
  }
  return (
    <Modal title="Opróżnić kosz?" onClose={onClose}>
      <div className="modal-body">
        <p>Wszystkie notatki z kosza zostaną usunięte na zawsze, na wszystkich urządzeniach.</p>
        <div className="modal-actions">
          <button type="button" onClick={onClose}>Anuluj</button>
          <button type="button" className="primary danger" disabled={phase !== 'ask'} onClick={() => void confirm()}>
            {phase === 'working' ? 'Usuwam…' : 'Usuń na zawsze'}
          </button>
        </div>
      </div>
    </Modal>
  );
}

/**
 * Pozycja listy. Przerysowuje się tylko wtedy, gdy zmieniło się to, co pokazuje — przy tysiącach notatek
 * przerysowanie całej listy po każdym kliknięciu było wyraźnie odczuwalne.
 */
const NoteRow = memo(function NoteRow({ item, selected, trash, onOpen }: {
  item: NoteListItem;
  selected: boolean;
  trash: boolean;
  onOpen: (noteId: string) => void;
}) {
  const { note, title, preview, notebookName } = item;
  return (
    <li>
      <button type="button" className={`note-item${selected ? ' selected' : ''}`} onClick={() => onOpen(note.id)}>
        <span className="note-title">
          {note.pinned && !trash && <span className="pin" title="Przypięta"><PinIcon size={14} /></span>}
          {title || <span className="untitled">Bez tytułu</span>}
        </span>
        <span className="note-meta">
          <span className="note-date">{shortDate(trash ? note.trashedAt! : note.editedAt)}</span>
          {notebookName && <span className="note-notebook">{notebookName}</span>}
          {preview && <span className="note-preview">{preview}</span>}
        </span>
      </button>
    </li>
  );
}, (a, b) =>
  a.selected === b.selected && a.trash === b.trash && a.onOpen === b.onOpen && a.item.title === b.item.title &&
  a.item.preview === b.item.preview && a.item.notebookName === b.item.notebookName &&
  a.item.note.pinned === b.item.note.pinned && a.item.note.editedAt === b.item.note.editedAt &&
  a.item.note.trashedAt === b.item.note.trashedAt);

/** Wybór: Wszystkie notatki / notatnik / Kosz, plus „Nowy notatnik”. */
function NotebookPicker({ filter, notebooks, onFilter, onCreate }: {
  filter: NoteFilter;
  notebooks: NotebookItem[];
  onFilter: (f: NoteFilter) => void;
  onCreate: () => void;
}) {
  const [open, setOpen] = useState(false);
  const label = filter.kind === 'all' ? 'Wszystkie notatki' : filter.kind === 'trash' ? 'Kosz'
    : notebooks.find((n) => n.notebook.id === filter.id)?.name ?? 'Notatnik';
  const is = (f: NoteFilter) => JSON.stringify(f) === JSON.stringify(filter);
  return (
    <div className="picker">
      <button type="button" className="picker-button" aria-haspopup="menu" aria-expanded={open} onClick={() => setOpen(!open)}>
        <span>{label}</span><ChevronDownIcon size={16} />
      </button>
      <Menu open={open} onClose={() => setOpen(false)}>
        <button type="button" role="menuitem" className={is({ kind: 'all' }) ? 'current' : ''}
          onClick={() => onFilter({ kind: 'all' })}>
          <NotebookIcon size={16} /> Wszystkie notatki
        </button>
        <div className="menu-sep" />
        {notebooks.map((n) => (
          <button type="button" role="menuitem" key={n.notebook.id}
            className={is({ kind: 'notebook', id: n.notebook.id }) ? 'current' : ''}
            onClick={() => onFilter({ kind: 'notebook', id: n.notebook.id })}>
            {n.notebook.kind === 'inbox' ? <InboxIcon size={16} /> : n.shared ? <UsersIcon size={16} /> : <NotebookIcon size={16} />}
            <span className="menu-label">{n.name}</span>
            {n.role === 'viewer' && <span className="muted">tylko czyta</span>}
          </button>
        ))}
        <button type="button" role="menuitem" onClick={onCreate}><PlusIcon size={16} /> Nowy notatnik</button>
        <div className="menu-sep" />
        <button type="button" role="menuitem" className={is({ kind: 'trash' }) ? 'current' : ''}
          onClick={() => onFilter({ kind: 'trash' })}>
          <TrashIcon size={16} /> Kosz
        </button>
      </Menu>
    </div>
  );
}

/** Zmiana nazwy, udostępnianie, usunięcie / opuszczenie wybranego notatnika. */
function NotebookActions({ item, onDialog }: { item: NotebookItem; onDialog: (d: Dialog) => void }) {
  const [open, setOpen] = useState(false);
  const owner = item.role === 'owner';
  return (
    <div className="picker">
      <button type="button" className="icon-button" aria-label="Opcje notatnika" aria-haspopup="menu" onClick={() => setOpen(!open)}>
        <MoreIcon size={18} />
      </button>
      <Menu open={open} onClose={() => setOpen(false)} align="right">
        <button type="button" role="menuitem" onClick={() => onDialog({ kind: 'share', item })}>
          <UsersIcon size={16} /> {owner ? 'Udostępnij…' : 'Kto ma dostęp'}
        </button>
        {item.role !== 'viewer' && (
          <button type="button" role="menuitem" onClick={() => onDialog({ kind: 'rename', item })}>Zmień nazwę</button>
        )}
        <button type="button" role="menuitem" className="danger" onClick={() => onDialog({ kind: 'delete', item })}>
          {owner ? 'Usuń notatnik' : 'Opuść notatnik'}
        </button>
      </Menu>
    </div>
  );
}

function Footer({ onInvites, onTheme, onImport }: { onInvites: () => void; onTheme: () => void; onImport: () => void }) {
  const status = useSyncExternalStore(scheduler.subscribe, scheduler.getSnapshot);
  const unsent = useLiveQuery(() => db.outbox.count(), []) ?? 0;
  const user = session.user;
  const [menu, setMenu] = useState(false);
  const [server, setServer] = useState<string | null>(null);
  // Wersja serwera (GET /health) — przydaje się przy sprawdzaniu, czy aktualizacja dotarła wszędzie
  useEffect(() => {
    fetch(`${API_BASE}/health`).then((r) => r.json()).then((h: { version?: string }) => setServer(h.version ?? null), () => {});
  }, []);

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
        <span className="app-version" title={`Mind's Pen ${APP_VERSION}${server ? ` · serwer ${server}` : ''}`}>
          · v{APP_VERSION}
        </span>
      </span>
      <span className="user picker">
        <button type="button" className="text-button" aria-haspopup="menu" onClick={() => setMenu(!menu)}>
          {user?.displayName} <ChevronDownIcon size={14} />
        </button>
        <Menu open={menu} onClose={() => setMenu(false)} align="right">
          {user?.role === 'admin' && (
            <button type="button" role="menuitem" onClick={onInvites}><MailIcon size={16} /> Zaproszenia</button>
          )}
          <button type="button" role="menuitem" onClick={onTheme}><PaletteIcon size={16} /> Motyw…</button>
          <button type="button" role="menuitem" onClick={onImport}><ImportIcon size={16} /> Import z Evernote…</button>
          <button type="button" role="menuitem" onClick={() => void logout()}><LogoutIcon size={16} /> Wyloguj</button>
          <div className="menu-sep" />
          <div className="menu-title">Mind's Pen {APP_VERSION}{server ? ` · serwer ${server}` : ''}</div>
        </Menu>
      </span>
    </footer>
  );
}

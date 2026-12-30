import { useLiveQuery } from 'dexie-react-hooks';
import { Fragment, memo, useCallback, useEffect, useMemo, useRef, useState, useSyncExternalStore } from 'react';
import { API_BASE } from '../api/client';
import { db, repo, scheduler, session } from '../container';
import { saveDrafts } from '../data/drafts';
import { APP_VERSION } from '../version';
import { plural } from '../core/plural';
import { TRASH_DAYS, type NoteFilter, type NoteListItem, type NotebookItem } from '../data/notesRepo';
import { importState } from '../import/importState';
import type { SyncProgress } from '../sync/syncEngine';
import { DeleteNotebookDialog, DeleteNotebooksDialog, InvitesDialog, NameDialog, ShareDialog } from './FamilyDialogs';
import {
  CheckIcon, ChevronDownIcon, CloseIcon, CloudOffIcon, ExportIcon, FolderIcon, ImportIcon, InboxIcon, KeyIcon, LogoutIcon, MailIcon, MoreIcon, NotebookIcon, KeyboardIcon, PaletteIcon, PinIcon, PlusIcon, SearchIcon,
  SyncIcon, TrashIcon, UsersIcon,
} from './icons';
import { Menu, Modal } from './Modal';
import { isDesktop } from '../platform';
import { useShortcuts, withShortcut } from '../shortcuts';
import { DataFolderDialog } from './DataFolderDialog';
import { setOnClose, useOnClose } from './DesktopShell';
import { EraseDialog } from './EraseDialog';
import { ExportDialog } from './ExportDialog';
import { ImportDialog } from './ImportDialog';
import { ChangePasswordDialog, UsersDialog } from './PasswordDialogs';
import { SendProgress, worthShowingProgress } from './SendProgress';
import { ScrollTopButton } from './ScrollTopButton';
import { describeSharing, SharedBadge } from './SharedBadge';
import { ShortcutsDialog } from './ShortcutsDialog';
import { ThemeDialog } from './ThemeDialog';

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
  | { kind: 'delete'; item: NotebookItem } | { kind: 'deleteMany' } | { kind: 'emptyTrash' } | { kind: 'trashNotes'; ids: string[] } | { kind: 'invites' } | { kind: 'theme' } | { kind: 'import' }
  | { kind: 'dataFolder' } | { kind: 'shortcuts' } | { kind: 'export' } | { kind: 'erase' }
  | { kind: 'password' } | { kind: 'users' };

/** Lista notatek z wyborem notatnika, wyszukiwaniem, przyciskiem „Nowa notatka” i stanem synchronizacji. */
export function NotesList({ filter, onFilter, selectedId, onOpen, onNew }: Props) {
  const [query, setQuery] = useState('');
  const [dialog, setDialog] = useState<Dialog | null>(null);
  useShortcuts();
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
  const sharedWithMe = useLiveQuery(() => repo.hasNotesSharedWithMe(), []) ?? false;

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
  /** Usunięto notatniki: jeśli otwarty był jeden z nich, wracamy do wszystkich notatek. */
  const leaveDeleted = (ids: string[]) => {
    if (filter.kind === 'notebook' && ids.includes(filter.id)) onFilter({ kind: 'all' });
  };
  const own = useMemo(() => (notebooks ?? []).filter((n) => n.role === 'owner' && n.notebook.kind !== 'inbox'), [notebooks]);

  // Inny notatnik albo wyszukiwanie — nowa lista zaczyna się od góry
  const listRef = useRef<HTMLUListElement>(null);
  useEffect(() => {
    listRef.current?.scrollTo({ top: 0 });
  }, [filter, query]);

  // Zaznaczanie wielu notatek; null — zwykła lista. Liczą się tylko zaznaczone notatki widoczne na liście,
  // żeby po zmianie wyszukiwania nie usunąć czegoś, czego nie widać
  const [marked, setMarked] = useState<ReadonlySet<string> | null>(null);
  // Do kosza wyrzuca się przez notatnik — notatki udostępnione mi pojedynczo i z notatników tylko do czytania zostają
  const editable = useMemo(() => new Set(notebooks?.filter((n) => n.role !== 'viewer').map((n) => n.notebook.id)), [notebooks]);
  const selectable = useMemo(
    () => (marked ? (items ?? []).filter((i) => editable.has(i.note.notebookId)).map((i) => i.note.id) : []),
    [marked !== null, items, editable],
  );
  const markedIds = marked ? selectable.filter((id) => marked.has(id)) : [];
  const allMarked = markedIds.length > 0 && markedIds.length === selectable.length;
  const selectableRef = useRef(selectable);
  selectableRef.current = selectable;
  const anchor = useRef<string | null>(null);
  const stopMarking = useCallback(() => setMarked(null), []);
  /** Zaznacza albo odznacza notatkę; z Shiftem — wszystkie od poprzednio klikniętej. */
  const toggle = useCallback((id: string, range: boolean) => {
    const ids = selectableRef.current;
    const from = range && anchor.current ? ids.indexOf(anchor.current) : -1;
    const to = ids.indexOf(id);
    anchor.current = id;
    setMarked((old) => {
      const next = new Set(old);
      const on = !next.has(id);
      for (const x of from < 0 ? [id] : ids.slice(Math.min(from, to), Math.max(from, to) + 1)) {
        if (on) next.add(x);
        else next.delete(x);
      }
      return next;
    });
  }, []);
  useEffect(stopMarking, [filter, stopMarking]);
  const marking = marked !== null;
  useEffect(() => {
    if (!marking || dialog) return;
    const onKey = (e: KeyboardEvent) => e.key === 'Escape' && stopMarking();
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [marking, dialog, stopMarking]);
  const startMarking = () => {
    anchor.current = null;
    setMarked(new Set());
  };
  const canMark = !trash && filter.kind !== 'shared' && current?.role !== 'viewer' && (items?.length ?? 0) > 0;

  const emptyText = query ? 'Nic nie znaleziono.'
    : trash ? 'Kosz jest pusty. Notatki trafiają tu po usunięciu i znikają po 30 dniach.'
      : filter.kind === 'shared' ? 'Nikt nie udostępnił Ci teraz żadnej pojedynczej notatki.'
        : 'Nie ma tu jeszcze notatek. Zacznij od „Nowa notatka”.';

  return (
    <nav className="sidebar" aria-label="Notatki">
      <div className="sidebar-top">
        {marking ? (
          <div className="notebook-bar marking-bar">
            <button type="button" className="icon-button" aria-label="Zakończ zaznaczanie" onClick={stopMarking}><CloseIcon size={18} /></button>
            <span className="marked-count" role="status">Wybrano {markedIds.length}</span>
            <button type="button" className="text-button" disabled={selectable.length === 0}
              onClick={() => setMarked(new Set(allMarked ? [] : selectable))}>
              {allMarked ? 'Odznacz wszystkie' : 'Zaznacz wszystkie'}
            </button>
          </div>
        ) : (
          <div className="notebook-bar">
            <NotebookPicker filter={filter} notebooks={notebooks ?? []} sharedWithMe={sharedWithMe} onFilter={onFilter}
              onCreate={() => setDialog({ kind: 'create' })} onDialog={setDialog}
              onDeleteMany={own.length > 1 ? () => setDialog({ kind: 'deleteMany' }) : undefined} />
            {(canMark || (current && current.notebook.kind !== 'inbox')) && (
              <NotebookActions item={current} onDialog={setDialog} onMark={canMark ? startMarking : undefined} />
            )}
            {trash && (items?.length ?? 0) > 0 && (
              <button type="button" className="text-button" onClick={() => setDialog({ kind: 'emptyTrash' })}>Opróżnij kosz</button>
            )}
          </div>
        )}
        <div className="search">
          <SearchIcon size={18} />
          <input type="search" placeholder={trash ? 'Szukaj w koszu' : 'Szukaj'} aria-label="Szukaj w notatkach"
            value={query} onChange={(e) => setQuery(e.target.value)} />
        </div>
        {marking && (
          <button type="button" className="primary danger new-note" disabled={markedIds.length === 0}
            onClick={() => setDialog({ kind: 'trashNotes', ids: markedIds })}>
            <TrashIcon size={18} /> Przenieś do kosza
          </button>
        )}
        {!marking && !trash && current?.role !== 'viewer' && (
          <button type="button" className="primary new-note only-wide" onClick={onNew} title={withShortcut('Nowa notatka', 'newNote')}>
            <PlusIcon size={18} /> Nowa notatka
          </button>
        )}
      </div>
      <ul className="note-list" ref={listRef}>
        {items?.map((item) => (
          <NoteRow key={item.note.id} item={item} selected={item.note.id === selectedId} trash={trash} onOpen={onOpen}
            mark={!marked ? 'none' : !editable.has(item.note.notebookId) ? 'locked' : marked.has(item.note.id) ? 'on' : 'off'}
            onToggle={toggle} />
        ))}
        {items && items.length === 0 && <li className="empty-list">{emptyText}</li>}
      </ul>
      <div className="scroll-top-place"><ScrollTopButton target={listRef} /></div>
      <Footer onInvites={() => setDialog({ kind: 'invites' })} onTheme={() => setDialog({ kind: 'theme' })}
        onImport={() => setDialog({ kind: 'import' })} onDataFolder={() => setDialog({ kind: 'dataFolder' })}
        onShortcuts={() => setDialog({ kind: 'shortcuts' })} onExport={() => setDialog({ kind: 'export' })}
        onErase={() => setDialog({ kind: 'erase' })} onPassword={() => setDialog({ kind: 'password' })}
        onUsers={() => setDialog({ kind: 'users' })} />
      {!marking && !trash && current?.role !== 'viewer' && (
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
        <DeleteNotebookDialog item={dialog.item} onClose={close} onDone={() => leaveDeleted([dialog.item.notebook.id])} />
      )}
      {dialog?.kind === 'password' && <ChangePasswordDialog onClose={close} />}
      {dialog?.kind === 'users' && <UsersDialog onClose={close} />}
      {dialog?.kind === 'erase' && (
        <EraseDialog notebooks={notebooks ?? []} onExport={() => setDialog({ kind: 'export' })} onClose={close} />
      )}
      {dialog?.kind === 'deleteMany' && <DeleteNotebooksDialog items={own} onClose={close} onDone={leaveDeleted} />}
      {dialog?.kind === 'emptyTrash' && (
        <BulkDialog question="Opróżnić kosz?" action="Usuń na zawsze"
          text="Wszystkie notatki z kosza zostaną usunięte na zawsze, na wszystkich urządzeniach."
          title="Opróżnianie kosza" progress="Kosz jest pusty. Usuwam notatki z serwera…"
          run={() => repo.emptyTrash()} onClose={close} />
      )}
      {dialog?.kind === 'trashNotes' && (
        <BulkDialog question={`Przenieść do kosza ${plural(dialog.ids.length, 'notatkę', 'notatki', 'notatek')}?`}
          action="Przenieś do kosza" text={`Przez ${TRASH_DAYS} dni można je przywrócić z kosza.`}
          title="Przenoszenie do kosza" progress="Notatki są już w koszu. Zapisuję zmiany na serwerze…"
          run={() => repo.moveManyToTrash(dialog.ids)} onDone={stopMarking} onClose={close} />
      )}
      {dialog?.kind === 'invites' && <InvitesDialog onClose={close} />}
      {dialog?.kind === 'theme' && <ThemeDialog onClose={close} />}
      {dialog?.kind === 'export' && <ExportDialog notebookId={filter.kind === 'notebook' ? filter.id : null} onClose={close} />}
      {dialog?.kind === 'shortcuts' && <ShortcutsDialog onClose={close} />}
      {dialog?.kind === 'dataFolder' && <DataFolderDialog onClose={close} />}
      {dialog?.kind === 'import' && (
        <ImportDialog onClose={close} onDone={(id) => {
          close();
          onFilter(id ? { kind: 'notebook', id } : { kind: 'all' });
        }} />
      )}
    </nav>
  );
}

/** Potwierdzenie operacji na wielu notatkach, a po nim postęp wysyłania (gdy zmian jest dużo). */
function BulkDialog({ question, text, action, title, progress, run, onDone, onClose }: {
  question: string;
  text: string;
  action: string;
  /** Tytuł i opis w trakcie wysyłania na serwer. */
  title: string;
  progress: string;
  run: () => Promise<unknown>;
  /** Zmiana zapisana na tym urządzeniu. */
  onDone?: () => void;
  onClose: () => void;
}) {
  const [phase, setPhase] = useState<'ask' | 'working' | 'sending'>('ask');
  const confirm = async () => {
    setPhase('working');
    try {
      await run();
      onDone?.();
      if (await worthShowingProgress()) setPhase('sending');
      else onClose();
    } catch (e) {
      console.error(`${title} — błąd`, e);
      setPhase('ask');
    }
  };
  if (phase === 'sending') {
    return <Modal title={title} onClose={onClose}><SendProgress label={progress} onClose={onClose} /></Modal>;
  }
  return (
    <Modal title={question} onClose={onClose}>
      <div className="modal-body">
        <p>{text}</p>
        <div className="modal-actions">
          <button type="button" onClick={onClose}>Anuluj</button>
          <button type="button" className="primary danger" disabled={phase !== 'ask'} onClick={() => void confirm()}>
            {phase === 'working' ? 'Usuwam…' : action}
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
const NoteRow = memo(function NoteRow({ item, selected, trash, mark, onOpen, onToggle }: {
  item: NoteListItem;
  selected: boolean;
  trash: boolean;
  /** Zaznaczanie: wyłączone, zaznaczona, niezaznaczona, nie wolno (notatka tylko do czytania). */
  mark: 'none' | 'on' | 'off' | 'locked';
  onToggle: (noteId: string, range: boolean) => void;
  onOpen: (noteId: string) => void;
}) {
  const { note, title, preview, notebookName, notebookShared, sharing } = item;
  const marking = mark !== 'none';
  return (
    <li>
      <button type="button" className={`note-item${(marking ? mark === 'on' : selected) ? ' selected' : ''}${marking ? ' marking' : ''}`}
        role={marking ? 'checkbox' : undefined} aria-checked={marking ? mark === 'on' : undefined} disabled={mark === 'locked'}
        title={mark === 'locked' ? 'Tej notatki nie możesz wyrzucić do kosza' : undefined}
        onClick={(e) => (marking ? onToggle(note.id, e.shiftKey) : onOpen(note.id))}>
        {marking && <span className="mark">{mark === 'on' && <CheckIcon size={14} />}</span>}
        <span className="note-title">
          {note.pinned && !trash && <span className="pin" title="Przypięta"><PinIcon size={14} /></span>}
          {title ? <span className="note-title-text">{title}</span> : <span className="untitled">Bez tytułu</span>}
          {sharing && <SharedBadge label={describeSharing(sharing)} />}
        </span>
        <span className="note-meta">
          <span className="note-date">{shortDate(trash ? note.trashedAt! : note.editedAt)}</span>
          {notebookName && (
            <span className="note-notebook" title={notebookShared ? `Notatnik „${notebookName}” jest udostępniony` : undefined}>
              {notebookShared && <UsersIcon size={12} />}<span>{notebookName}</span>
            </span>
          )}
          {preview && <span className="note-preview">{preview}</span>}
        </span>
      </button>
    </li>
  );
}, (a, b) =>
  a.selected === b.selected && a.trash === b.trash && a.mark === b.mark && a.onOpen === b.onOpen && a.onToggle === b.onToggle && a.item.title === b.item.title &&
  a.item.preview === b.item.preview && a.item.notebookName === b.item.notebookName &&
  a.item.notebookShared === b.item.notebookShared &&
  (a.item.sharing && describeSharing(a.item.sharing)) === (b.item.sharing && describeSharing(b.item.sharing)) &&
  a.item.note.pinned === b.item.note.pinned && a.item.note.editedAt === b.item.note.editedAt &&
  a.item.note.trashedAt === b.item.note.trashedAt);

/** Wybór: Wszystkie notatki / notatnik / Kosz, plus „Nowy notatnik”. */
function NotebookPicker({ filter, notebooks, sharedWithMe, onFilter, onCreate, onDialog, onDeleteMany }: {
  filter: NoteFilter;
  notebooks: NotebookItem[];
  /** Czy pokazać „Udostępnione mi” (ktoś udostępnił mi pojedynczą notatkę). */
  sharedWithMe: boolean;
  onFilter: (f: NoteFilter) => void;
  onCreate: () => void;
  onDialog: (d: Dialog) => void;
  onDeleteMany?: () => void;
}) {
  const [open, setOpen] = useState(false);
  /** Notatnik z rozwiniętymi opcjami („⋯”) — pokazane pod nim, bo lista się przewija i drugie menu byłoby ucięte. */
  const [expanded, setExpanded] = useState<string | null>(null);
  const close = () => {
    setOpen(false);
    setExpanded(null);
  };
  const current = filter.kind === 'notebook' ? notebooks.find((n) => n.notebook.id === filter.id) : undefined;
  const label = filter.kind === 'all' ? 'Wszystkie notatki' : filter.kind === 'trash' ? 'Kosz' : filter.kind === 'shared' ? 'Udostępnione mi'
    : current?.name ?? 'Notatnik';
  const is = (f: NoteFilter) => JSON.stringify(f) === JSON.stringify(filter);
  return (
    <div className="picker">
      <button type="button" className="picker-button" aria-haspopup="menu" aria-expanded={open} onClick={() => (open ? close() : setOpen(true))}>
        <span>{label}</span>{current?.shared && <SharedBadge label="Notatnik udostępniony" />}<ChevronDownIcon size={16} />
      </button>
      <Menu open={open} onClose={close}>
        <button type="button" role="menuitem" className={is({ kind: 'all' }) ? 'current' : ''}
          onClick={() => onFilter({ kind: 'all' })}>
          <NotebookIcon size={16} /> Wszystkie notatki
        </button>
        {(sharedWithMe || filter.kind === 'shared') && (
          <button type="button" role="menuitem" className={is({ kind: 'shared' }) ? 'current' : ''}
            onClick={() => onFilter({ kind: 'shared' })}>
            <UsersIcon size={16} /> Udostępnione mi
          </button>
        )}
        <div className="menu-sep" />
        {notebooks.map((n) => {
          const id = n.notebook.id;
          return (
            <Fragment key={id}>
              <div className="menu-row">
                <button type="button" role="menuitem" className={is({ kind: 'notebook', id }) ? 'current' : ''}
                  onClick={() => onFilter({ kind: 'notebook', id })}>
                  {n.notebook.kind === 'inbox' ? <InboxIcon size={16} /> : <NotebookIcon size={16} />}
                  <span className="menu-label">{n.name}</span>
                  {n.shared && <SharedBadge label="Notatnik udostępniony" />}
                  {n.role === 'viewer' && <span className="muted">tylko czyta</span>}
                </button>
                {n.notebook.kind !== 'inbox' && (
                  <button type="button" className="menu-more" aria-label={`Opcje notatnika „${n.name}”`} title="Opcje"
                    aria-expanded={expanded === id}
                    onClick={(e) => {
                      e.stopPropagation(); // menu zostaje otwarte
                      setExpanded(expanded === id ? null : id);
                    }}>
                    <MoreIcon size={16} />
                  </button>
                )}
              </div>
              {expanded === id && <div className="menu-sub"><NotebookMenuItems item={n} onDialog={onDialog} /></div>}
            </Fragment>
          );
        })}
        <button type="button" role="menuitem" onClick={onCreate}><PlusIcon size={16} /> Nowy notatnik</button>
        {onDeleteMany && (
          <button type="button" role="menuitem" onClick={onDeleteMany}><TrashIcon size={16} /> Usuń kilka notatników…</button>
        )}
        <div className="menu-sep" />
        <button type="button" role="menuitem" className={is({ kind: 'trash' }) ? 'current' : ''}
          onClick={() => onFilter({ kind: 'trash' })}>
          <TrashIcon size={16} /> Kosz
        </button>
      </Menu>
    </div>
  );
}

/** Opcje notatnika (nie Skrzynki): udostępnianie, zmiana nazwy, usunięcie / opuszczenie. */
function NotebookMenuItems({ item, onDialog }: { item: NotebookItem; onDialog: (d: Dialog) => void }) {
  const owner = item.role === 'owner';
  return (
    <>
      <button type="button" role="menuitem" onClick={() => onDialog({ kind: 'share', item })}>
        <UsersIcon size={16} /> {owner ? 'Udostępnij…' : 'Kto ma dostęp'}
      </button>
      {item.role !== 'viewer' && (
        <button type="button" role="menuitem" onClick={() => onDialog({ kind: 'rename', item })}>Zmień nazwę</button>
      )}
      <button type="button" role="menuitem" className="danger" onClick={() => onDialog({ kind: 'delete', item })}>
        {owner ? 'Usuń notatnik' : 'Opuść notatnik'}
      </button>
    </>
  );
}

/** Zaznaczanie notatek, a w zwykłym notatniku także zmiana nazwy, udostępnianie, usunięcie / opuszczenie. */
function NotebookActions({ item, onDialog, onMark }: {
  item: NotebookItem | undefined;
  onDialog: (d: Dialog) => void;
  onMark?: () => void;
}) {
  const [open, setOpen] = useState(false);
  return (
    <div className="picker">
      <button type="button" className="icon-button" aria-label="Opcje" aria-haspopup="menu" onClick={() => setOpen(!open)}>
        <MoreIcon size={18} />
      </button>
      <Menu open={open} onClose={() => setOpen(false)} align="right">
        {onMark && <button type="button" role="menuitem" onClick={onMark}><CheckIcon size={16} /> Zaznacz notatki</button>}
        {item && item.notebook.kind !== 'inbox' && <NotebookMenuItems item={item} onDialog={onDialog} />}
      </Menu>
    </div>
  );
}

/** Mniej zmian niż tyle synchronizuje się w mgnieniu oka — licznik tylko by migał. */
const WORTH_COUNTING = 100;
const count = new Intl.NumberFormat('pl-PL', { useGrouping: 'always' });

/** Napis i część całości dla trwającej synchronizacji; undefined — zwykłe „Synchronizuję…”. */
function syncLabel(p: SyncProgress | null): { text: string; hint: string; part?: number } | undefined {
  if (!p || (p.phase === 'files' ? (p.total ?? 0) < 2 : (p.total ?? p.done) < WORTH_COUNTING)) return undefined;
  const verb = p.phase === 'pull' ? 'Pobieram' : p.phase === 'push' ? 'Wysyłam' : 'Wysyłam pliki';
  return {
    text: p.total === null ? `${verb} ${count.format(p.done)}…` : `${verb} ${count.format(p.done)}/${count.format(p.total)}`,
    hint: p.phase === 'files' ? 'Zdjęcia i załączniki' : 'Liczba zmian: notatki, ich linie i załączniki',
    part: p.total ? p.done / p.total : undefined,
  };
}

function Footer({ onInvites, onTheme, onImport, onDataFolder, onShortcuts, onExport, onErase, onPassword, onUsers }: {
  onInvites: () => void;
  onTheme: () => void;
  onImport: () => void;
  onDataFolder: () => void;
  onShortcuts: () => void;
  onExport: () => void;
  onErase: () => void;
  onPassword: () => void;
  onUsers: () => void;
}) {
  const status = useSyncExternalStore(scheduler.subscribe, scheduler.getSnapshot);
  const progress = syncLabel(useSyncExternalStore(scheduler.subscribe, scheduler.getProgress));
  const unsent = useLiveQuery(() => db.outbox.count(), []) ?? 0;
  const user = session.user;
  const onClose = useOnClose();
  const [menu, setMenu] = useState(false);
  const [server, setServer] = useState<string | null>(null);
  // Wersja serwera (GET /health) — przydaje się przy sprawdzaniu, czy aktualizacja dotarła wszędzie
  useEffect(() => {
    fetch(`${API_BASE}/health`).then((r) => r.json()).then((h: { version?: string }) => setServer(h.version ?? null), () => {});
  }, []);

  const logout = async () => {
    await saveDrafts().catch(() => {});
    // Czekamy tylko na wysłanie własnych zmian (pobieranie cudzych nie ma już znaczenia), i to nie bez końca
    if ((await db.outbox.count()) > 0) {
      await Promise.race([scheduler.now().catch(() => {}), new Promise((r) => setTimeout(r, 10_000))]);
    }
    const left = await db.outbox.count();
    const ok = left === 0 ||
      confirm(`${left} zmian nie zostało jeszcze wysłanych na serwer i po wylogowaniu przepadną. Wylogować mimo to?`);
    if (!ok) return;
    await session.logout();
  };

  return (
    <footer className="sidebar-footer">
      {status === 'syncing' && progress?.part !== undefined && (
        <span className="sync-bar" role="progressbar" aria-label={progress.text} aria-valuemin={0} aria-valuemax={100}
          aria-valuenow={Math.round(progress.part * 100)}>
          <span style={{ width: `${progress.part * 100}%` }} />
        </span>
      )}
      <span className={`sync-status ${status}`}>
        {status === 'syncing' && <><SyncIcon size={14} /> <span title={progress?.hint}>{progress?.text ?? 'Synchronizuję…'}</span></>}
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
            <>
              <button type="button" role="menuitem" onClick={onUsers}><UsersIcon size={16} /> Użytkownicy…</button>
              <button type="button" role="menuitem" onClick={onInvites}><MailIcon size={16} /> Zaproszenia…</button>
              <div className="menu-sep" />
            </>
          )}
          <button type="button" role="menuitem" onClick={onTheme}><PaletteIcon size={16} /> Motyw…</button>
          <button type="button" role="menuitem" className="only-wide" onClick={onShortcuts}><KeyboardIcon size={16} /> Skróty klawiszowe…</button>
          <button type="button" role="menuitem" onClick={onImport}><ImportIcon size={16} /> Import notatek…</button>
          <button type="button" role="menuitem" onClick={onExport}><ExportIcon size={16} /> Eksport notatek…</button>
          <button type="button" role="menuitem" className="danger" onClick={onErase}><TrashIcon size={16} /> Usuń wszystkie notatki…</button>
          {isDesktop && (
            <button type="button" role="menuitem" onClick={onDataFolder}><FolderIcon size={16} /> Folder z danymi…</button>
          )}
          {isDesktop && (
            <button type="button" role="menuitem" onClick={() => setOnClose(onClose === 'tray' ? 'quit' : 'tray')}>
              {onClose === 'tray' ? <CheckIcon size={16} /> : <span className="menu-indent" />} Po zamknięciu działaj w tle
            </button>
          )}
          <div className="menu-sep" />
          <button type="button" role="menuitem" onClick={onPassword}><KeyIcon size={16} /> Zmień hasło…</button>
          <button type="button" role="menuitem" onClick={() => void logout()}><LogoutIcon size={16} /> Wyloguj</button>
          <div className="menu-sep" />
          <div className="menu-title">Mind's Pen {APP_VERSION}{server ? ` · serwer ${server}` : ''}</div>
        </Menu>
      </span>
    </footer>
  );
}

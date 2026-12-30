import { useLiveQuery } from 'dexie-react-hooks';
import { useEffect, useRef, useState, useSyncExternalStore, type DragEvent, type MouseEvent, type ReactNode } from 'react';
import { db, repo } from '../../container';
import { openExternal } from '../../platform';
import { useShortcuts, withShortcut } from '../../shortcuts';
import type { NoteAccess, NotebookItem } from '../../data/notesRepo';
import type { NoteRecord, ValueMarkType } from '../../data/records';
import { NameDialog, ShareNoteDialog } from '../FamilyDialogs';
import { Menu, Modal } from '../Modal';
import { describeSharing, SharedBadge } from '../SharedBadge';
import { importFile } from '../../data/attachments';
import { addDraftSource } from '../../data/drafts';
import type { BlockType, MarkType } from '../../data/records';
import {
  BackIcon, BoldIcon, CheckListIcon, HeadingIcon, InboxIcon, ItalicIcon, ListIcon, NotebookIcon, NumberedIcon, PaperclipIcon,
  PinIcon, RestoreIcon, TrashIcon, UsersIcon, LinkIcon, IndentIcon, OutdentIcon, UndoIcon, RedoIcon, UnderlineIcon, StrikeIcon,
  ColorIcon, FontIcon, SizeIcon, GroupIcon, LinesIcon, PlusIcon,
} from '../icons';
import { NoteDocument, type DropTarget, type EditorMode } from './NoteDocument';
import { TitleField } from './TitleField';
import { docRoot, getDocSelection, type DocSelection } from './dom';
import { EditorModel, LIST_TYPES } from './editorModel';

const MODE_KEY = 'mindspen.editorMode';

/** Tryb edytora zapamiętany na tym urządzeniu (domyślnie ciągły tekst). */
function useEditorMode(): [EditorMode, (m: EditorMode) => void] {
  const [mode, setMode] = useState<EditorMode>(() => (localStorage.getItem(MODE_KEY) === 'lines' ? 'lines' : 'text'));
  return [mode, (m) => {
    localStorage.setItem(MODE_KEY, m);
    setMode(m);
  }];
}

interface Props {
  noteId: string;
  isNew: boolean;
  onBack: () => void;
  onTrashed: (noteId: string) => void;
  /** Krótki komunikat dla użytkownika (np. plik za duży). */
  onMessage: (text: string) => void;
  /** Notatka usunięta na zawsze (z kosza). */
  onDeleted: () => void;
}

/** Edytor notatki: nagłówek z akcjami, pasek formatowania i bloki. */
export function Editor({ noteId, isNew, onBack, onTrashed, onMessage, onDeleted }: Props) {
  const [model, setModel] = useState<EditorModel | null>(null);
  const note = useLiveQuery(() => repo.note(noteId).then((n) => n ?? null), [noteId]);
  const notebooks = useLiveQuery(() => repo.notebooks(), []);
  const access = useLiveQuery(() => repo.noteAccess(noteId).then((a) => a ?? null), [noteId]);
  const notebook = note && notebooks?.find((n) => n.notebook.id === note.notebookId);
  const trashed = !!note && note.trashedAt !== null;
  // Uprawnienia znane dopiero po wczytaniu notatki i notatników; do tego czasu nie tworzymy modelu
  const readOnly = note === undefined || notebooks === undefined || access === undefined ? undefined : trashed || !access?.edit;

  useEffect(() => {
    if (readOnly === undefined) return;
    const m = new EditorModel(repo, noteId, isNew, (file) => importFile(db, file), readOnly);
    setModel(m);
    void m.load();
    const forget = addDraftSource(m);
    return () => {
      forget();
      void m.dispose();
    };
  }, [noteId, isNew, readOnly]);

  // Notatka usunięta na innym urządzeniu, odebrany dostęp albo właściciel wyrzucił ją do kosza — wracamy do listy
  const gone = note === null || (trashed && !!access?.sharedWithMe);
  useEffect(() => {
    if (gone) onBack();
  }, [gone, onBack]);

  if (!model || model.noteId !== noteId || !note || !access || model.readOnly !== readOnly) return <div className="editor" />;
  return (
    <EditorBody model={model} note={note} access={access} notebook={notebook ?? undefined} notebooks={notebooks ?? []} trashed={trashed}
      onBack={onBack} onTrashed={onTrashed} onMessage={onMessage} onDeleted={onDeleted} />
  );
}

interface BodyProps extends Pick<Props, 'onBack' | 'onTrashed' | 'onMessage' | 'onDeleted'> {
  model: EditorModel;
  note: NoteRecord;
  access: NoteAccess;
  notebook: NotebookItem | undefined;
  notebooks: NotebookItem[];
  trashed: boolean;
}

function EditorBody({ model, note, access, notebook, notebooks, trashed, onBack, onTrashed, onMessage, onDeleted }: BodyProps) {
  const readOnly = model.readOnly;
  const [moveOpen, setMoveOpen] = useState(false);
  const [newNotebook, setNewNotebook] = useState(false);
  const [sharing, setSharing] = useState(false);
  const [link, setLink] = useState<{ id: string; start: number; end: number; href: string } | null>(null);
  const [drop, setDrop] = useState<DropTarget | null>(null);
  const [mode, setMode] = useEditorMode();
  useShortcuts(); // zmiana skrótu od razu widoczna w podpowiedziach przycisków
  const isBlockDrag = (e: DragEvent) => [...e.dataTransfer.types].includes('application/x-mindspen-block');

  /** Okno linku: dla zaznaczenia albo dla linku pod kursorem. */
  const openLink = (r: DocSelection) => {
    if (r.startId !== r.endId) return onMessage('Link można dodać w obrębie jednej linii.');
    const { startId: id, start, end } = r;
    const existing = model.linkAt(id, start);
    if (start === end && existing) setLink({ id, start: existing.start, end: existing.end, href: existing.href ?? '' });
    else if (start < end) setLink({ id, start, end, href: existing?.href ?? '' });
    else onMessage('Zaznacz tekst, który ma stać się linkiem.');
  };
  const targets = notebooks.filter((n) => n.role !== 'viewer' && n.notebook.id !== note.notebookId);
  useSyncExternalStore(model.subscribe, model.getSnapshot);
  const fileInput = useRef<HTMLInputElement>(null);
  const [dragging, setDragging] = useState(false);
  const fileErrors = (errors: string[]) => errors.length > 0 && onMessage(errors.join(' '));
  const addFiles = (files: File[], afterId?: string | null) => {
    if (readOnly) return;
    if (files.length > 0) void model.addFiles(files, afterId === undefined ? model.focusedId : afterId).then(fileErrors);
  };
  const hasFiles = (e: DragEvent) => [...e.dataTransfer.types].includes('Files');

  /** Zaznaczenie w notatce (może obejmować kilka linii) — dla przycisków formatowania. */
  const selection = () => {
    const root = docRoot();
    return root ? getDocSelection(root) : null;
  };
  const mark = (type: MarkType) => {
    const s = selection();
    if (s) model.toggleMarkRange(s, type);
  };
  const blockType = (type: BlockType, level: number | null = null) => model.toggleType(type, level);
  const focused = model.block(model.focusedId ?? '');

  // Przyciski nie zabierają kursora z tekstu
  const keep = (e: MouseEvent) => e.preventDefault();

  return (
    <div className="editor">
      <header className="editor-bar">
        <button type="button" className="icon-button only-narrow" onClick={onBack} aria-label="Wróć do listy">
          <BackIcon />
        </button>
        {!readOnly && <div className="toolbar" role="toolbar" aria-label="Formatowanie" onMouseDown={keep}>
          <ToolButton label="Lista zadań" active={focused?.type === 'checkbox'} onClick={() => blockType('checkbox')}>
            <CheckListIcon />
          </ToolButton>
          <ToolButton label="Lista" active={focused?.type === 'bullet'} onClick={() => blockType('bullet')}>
            <ListIcon />
          </ToolButton>
          <ToolButton label="Lista numerowana" active={focused?.type === 'numbered'} onClick={() => blockType('numbered')}>
            <NumberedIcon />
          </ToolButton>
          <ToolButton label="Nagłówek" active={focused?.type === 'heading'} onClick={() => blockType('heading', 1)}>
            <HeadingIcon />
          </ToolButton>
          <span className="toolbar-sep" />
          <ToolButton label={withShortcut('Pogrubienie', 'bold')} onClick={() => mark('bold')}>
            <BoldIcon />
          </ToolButton>
          <ToolButton label={withShortcut('Kursywa', 'italic')} onClick={() => mark('italic')}>
            <ItalicIcon />
          </ToolButton>
          <ToolButton label={withShortcut('Podkreślenie', 'underline')} onClick={() => mark('underline')}>
            <UnderlineIcon />
          </ToolButton>
          <ToolButton label={withShortcut('Przekreślenie', 'strike')} onClick={() => mark('strike')}>
            <StrikeIcon />
          </ToolButton>
          {STYLE_MENUS.map((menu) => (
            <StyleMenu key={menu.type} menu={menu} onPick={(value) => {
              const s = selection();
              if (!s || (s.startId === s.endId && s.start === s.end)) return onMessage('Zaznacz tekst, który chcesz zmienić.');
              model.setStyleRange(s, menu.type, value);
            }} />
          ))}
          <ToolButton label={withShortcut('Link', 'link')} onClick={() => {
            const s = selection();
            if (s) openLink(s);
            else onMessage('Zaznacz tekst, który ma stać się linkiem.');
          }}>
            <LinkIcon />
          </ToolButton>
          {focused && LIST_TYPES.has(focused.type) && (
            <>
              <ToolButton label={withShortcut('Zmniejsz wcięcie', 'outdent')} onClick={() => model.setIndent(focused.id, focused.indent - 1)}>
                <OutdentIcon />
              </ToolButton>
              <ToolButton label={withShortcut('Zwiększ wcięcie', 'indent')} onClick={() => model.setIndent(focused.id, focused.indent + 1)}>
                <IndentIcon />
              </ToolButton>
            </>
          )}
          <span className="toolbar-sep" />
          <ToolButton label={model.inGroup(model.focusedId) ? 'Rozdziel blok (z powrotem zwykły tekst)' : 'Zrób blok z zaznaczonych linii (do przesuwania)'}
            active={model.inGroup(model.focusedId)} onClick={() => {
              const s = selection();
              if (s) model.toggleGroup(s);
              else onMessage('Zaznacz linie, które mają stać się blokiem.');
            }}>
            <GroupIcon />
          </ToolButton>
          <ToolButton label={mode === 'lines' ? 'Każda linia osobno — włączone (kliknij: ciągły tekst)' : 'Każda linia osobno (przesuwanie pojedynczych linii)'}
            active={mode === 'lines'} onClick={() => setMode(mode === 'lines' ? 'text' : 'lines')}>
            <LinesIcon />
          </ToolButton>
          <span className="toolbar-sep" />
          <ToolButton label={withShortcut('Cofnij', 'undo')} disabled={!model.canUndo} onClick={() => model.undo()}>
            <UndoIcon />
          </ToolButton>
          <ToolButton label={withShortcut('Ponów', 'redo')} disabled={!model.canRedo} onClick={() => model.redo()}>
            <RedoIcon />
          </ToolButton>
          <span className="toolbar-sep" />
          <ToolButton label="Dodaj zdjęcie lub plik" onClick={() => fileInput.current?.click()}>
            <PaperclipIcon />
          </ToolButton>
          <input ref={fileInput} type="file" multiple hidden onChange={(e) => {
            addFiles([...(e.target.files ?? [])]);
            e.target.value = '';
          }} />
        </div>}
        <div className="spacer" />
        {notebook && (
          <div className="picker">
            <button type="button" className="notebook-chip" disabled={readOnly || !access.manage}
              title={readOnly || !access.manage ? notebook.name : 'Przenieś do innego notatnika'} aria-haspopup="menu"
              onClick={() => setMoveOpen(!moveOpen)}>
              {notebook.notebook.kind === 'inbox' ? <InboxIcon size={15} /> : <NotebookIcon size={15} />}
              <span>{notebook.name}</span>
              {notebook.shared && <SharedBadge label="Notatnik udostępniony" />}
            </button>
            <Menu open={moveOpen} onClose={() => setMoveOpen(false)} align="right">
              <div className="menu-title">Przenieś do:</div>
              {targets.map((t) => (
                <button type="button" role="menuitem" key={t.notebook.id} onClick={() => void repo.moveNote(note.id, t.notebook.id)}>
                  {t.notebook.kind === 'inbox' ? <InboxIcon size={16} /> : <NotebookIcon size={16} />} {t.name}
                </button>
              ))}
              <button type="button" role="menuitem" className="menu-last" onClick={() => setNewNotebook(true)}>
                <PlusIcon size={16} /> Nowy notatnik…
              </button>
            </Menu>
          </div>
        )}
        {!trashed && (access.share || access.sharing) && (
          <ToolButton label={access.sharing ? describeSharing(access.sharing) : 'Udostępnij notatkę'} active={!!access.sharing}
            onClick={() => setSharing(true)}>
            <UsersIcon />
          </ToolButton>
        )}
        {!readOnly && access.manage && (
          <>
            <ToolButton label={model.pinned ? 'Odepnij' : 'Przypnij na górze listy'} active={model.pinned}
              onClick={() => model.togglePin()}>
              <PinIcon />
            </ToolButton>
            <ToolButton label="Przenieś do kosza" onClick={async () => {
              await model.moveToTrash();
              onTrashed(model.noteId);
            }}>
              <TrashIcon />
            </ToolButton>
          </>
        )}
      </header>
      {trashed && (
        <div className="banner">
          <span>Notatka jest w koszu{access.manage ? ' — usunie się na zawsze po 30 dniach.' : '.'}</span>
          {access.manage && (
            <>
              <button type="button" className="text-button" onClick={() => void repo.restoreFromTrash(note.id)}>
                <RestoreIcon size={16} /> Przywróć
              </button>
              <button type="button" className="text-button danger" onClick={() => void repo.deleteForever(note.id).then(onDeleted)}>
                Usuń na zawsze
              </button>
            </>
          )}
        </div>
      )}
      {!trashed && readOnly && (
        <div className="banner">
          {access.sharedWithMe ? `Tylko do odczytu — tę notatkę udostępnia Ci ${access.sharing!.ownerName}.`
            : `Tylko do odczytu — możesz czytać notatki z notatnika „${notebook?.name}”, ale nie zmieniać.`}
        </div>
      )}
      <div
        className={`editor-scroll${dragging ? ' dragging' : ''}`}
        onDragOver={(e) => {
          if (readOnly) return;
          if (isBlockDrag(e)) {
            // Przeciąganie linii / bloku: kreska pokazuje, gdzie trafi (nad albo pod linią albo blokiem pod kursorem)
            e.preventDefault();
            const unit = (e.target as HTMLElement).closest<HTMLElement>('[data-unit]');
            if (unit) {
              const r = unit.getBoundingClientRect();
              const next = { first: unit.dataset.first!, after: e.clientY > r.top + r.height / 2 };
              if (next.first !== drop?.first || next.after !== drop?.after) setDrop(next);
            }
            return;
          }
          if (!hasFiles(e)) return;
          e.preventDefault();
          setDragging(true);
        }}
        onDragLeave={(e) => {
          if (e.currentTarget !== e.target) return;
          setDragging(false);
          setDrop(null);
        }}
        onDrop={(e) => {
          const moved = e.dataTransfer.getData('application/x-mindspen-block');
          if (moved) {
            e.preventDefault();
            const ids = moved.split(',');
            if (drop && !ids.includes(drop.first)) {
              const unit = model.unitOf(drop.first);
              const i = model.blocks.findIndex((b) => b.id === unit[0]);
              let afterId = drop.after ? unit[unit.length - 1] : (model.blocks[i - 1]?.id ?? null);
              // Tuż za przenoszonym — to samo miejsce, tylko liczone od jego początku
              if (afterId && ids.includes(afterId)) afterId = model.blocks[model.blocks.findIndex((b) => b.id === ids[0]) - 1]?.id ?? null;
              model.moveUnit(ids, afterId);
            }
            setDrop(null);
            return;
          }
          if (!hasFiles(e)) return;
          e.preventDefault();
          setDragging(false);
          // Za blokiem, na który upuszczono pliki (albo na końcu notatki)
          const target = (e.target as HTMLElement).closest<HTMLElement>('[data-block-id]')?.dataset.blockId;
          addFiles([...e.dataTransfer.files], target ?? model.blocks[model.blocks.length - 1]?.id ?? null);
        }}
      >
        <article className="note" aria-label="Notatka">
          <TitleField model={model} title={note.title} readOnly={readOnly} />
          <NoteDocument model={model} mode={mode} readOnly={readOnly} drop={drop} onFileErrors={fileErrors} onLink={openLink} />
          <div className={`note-end${readOnly ? ' read-only' : ''}`} onClick={() => model.focusEnd()} />
        </article>
      </div>
      {sharing && (
        <ShareNoteDialog note={note} title={note.title || model.blocks.find((b) => b.text.trim())?.text.trim() || 'Bez tytułu'}
          access={access} notebook={notebook} onClose={() => setSharing(false)}
          onLeft={() => {
            setSharing(false);
            onBack();
          }} />
      )}
      {newNotebook && (
        <NameDialog title="Nowy notatnik dla tej notatki" onClose={() => setNewNotebook(false)}
          onSave={async (name) => { await repo.moveToNewNotebook(note.id, name); }} />
      )}
      {link && (
        <LinkDialog initial={link.href} onClose={() => setLink(null)}
          onSave={(href) => model.setLink(link.id, link.start, link.end, href)} />
      )}
    </div>
  );
}

/** Menu koloru, czcionki i rozmiaru (wartości z kontraktu — api/README.md, rozdział 4). */
const STYLE_MENUS: { type: ValueMarkType; label: string; icon: ReactNode; options: { value: string | null; name: string }[] }[] = [
  {
    type: 'color', label: 'Kolor tekstu', icon: <ColorIcon />,
    options: [
      { value: null, name: 'Domyślny' }, { value: 'red', name: 'Czerwony' }, { value: 'orange', name: 'Pomarańczowy' },
      { value: 'yellow', name: 'Żółty' }, { value: 'green', name: 'Zielony' }, { value: 'blue', name: 'Niebieski' },
      { value: 'purple', name: 'Fioletowy' }, { value: 'gray', name: 'Szary' },
    ],
  },
  {
    type: 'font', label: 'Czcionka', icon: <FontIcon />,
    options: [
      { value: null, name: 'Domyślna' }, { value: 'serif', name: 'Szeryfowa' }, { value: 'mono', name: 'Stała szerokość' },
      { value: 'hand', name: 'Odręczna' },
    ],
  },
  {
    type: 'size', label: 'Rozmiar tekstu', icon: <SizeIcon />,
    options: [
      { value: 'small', name: 'Mały' }, { value: null, name: 'Normalny' }, { value: 'large', name: 'Duży' },
      { value: 'huge', name: 'Bardzo duży' },
    ],
  },
];

function StyleMenu({ menu, onPick }: { menu: (typeof STYLE_MENUS)[number]; onPick: (value: string | null) => void }) {
  const [open, setOpen] = useState(false);
  return (
    <span className="picker">
      <ToolButton label={menu.label} onClick={() => setOpen(!open)}>{menu.icon}</ToolButton>
      <Menu open={open} onClose={() => setOpen(false)}>
        {menu.options.map((o) => (
          <button key={o.name} type="button" role="menuitem" onClick={() => onPick(o.value)}>
            <span className={o.value ? `m-${menu.type}-${o.value}` : ''}>
              {menu.type === 'color' && <span className="swatch-dot" aria-hidden="true" />} {o.name}
            </span>
          </button>
        ))}
      </Menu>
    </span>
  );
}

/** Adres linku: bez schematu dopisujemy https://; pusty = usuń link. */
function LinkDialog({ initial, onSave, onClose }: { initial: string; onSave: (href: string | null) => void; onClose: () => void }) {
  const [href, setHref] = useState(initial);
  const normalized = (v: string) => {
    const t = v.trim();
    if (!t) return null;
    return /^[a-z][a-z0-9+.-]*:/i.test(t) ? t : `https://${t}`;
  };
  return (
    <Modal title={initial ? 'Edytuj link' : 'Wstaw link'} onClose={onClose}>
      <form className="modal-body" onSubmit={(e) => {
        e.preventDefault();
        onSave(normalized(href));
        onClose();
      }}>
        <input type="text" inputMode="url" autoCapitalize="none" spellCheck={false} placeholder="np. mindspen.com" aria-label="Adres" value={href}
          onChange={(e) => setHref(e.target.value)} />
        <div className="modal-actions">
          {initial && (
            <button type="button" className="danger" onClick={() => { onSave(null); onClose(); }}>Usuń link</button>
          )}
          {initial && /^https?:/i.test(initial) && (
            <button type="button" onClick={() => openExternal(initial)}>Otwórz</button>
          )}
          <button type="submit" className="primary" disabled={!href.trim()}>Zapisz</button>
        </div>
      </form>
    </Modal>
  );
}

function ToolButton(props: {
  label: string;
  active?: boolean;
  disabled?: boolean;
  className?: string;
  onClick: () => void;
  children: ReactNode;
}) {
  return (
    <button type="button" className={`icon-button${props.active ? ' active' : ''} ${props.className ?? ''}`}
      title={props.label} aria-label={props.label} aria-pressed={props.active} disabled={props.disabled} onClick={props.onClick}>
      {props.children}
    </button>
  );
}

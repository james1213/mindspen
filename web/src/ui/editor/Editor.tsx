import { useLiveQuery } from 'dexie-react-hooks';
import { useEffect, useRef, useState, useSyncExternalStore, type DragEvent, type MouseEvent, type ReactNode } from 'react';
import { db, repo } from '../../container';
import type { NotebookItem } from '../../data/notesRepo';
import type { NoteRecord } from '../../data/records';
import { Menu } from '../Modal';
import { importFile } from '../../data/attachments';
import type { BlockType, MarkType } from '../../data/records';
import {
  BackIcon, BoldIcon, CheckListIcon, HeadingIcon, InboxIcon, ItalicIcon, ListIcon, NotebookIcon, NumberedIcon, PaperclipIcon,
  PinIcon, RestoreIcon, TrashIcon, UsersIcon,
} from '../icons';
import { BlockView } from './BlockView';
import { TitleField } from './TitleField';
import { getSelection } from './dom';
import { EditorModel, LIST_TYPES, type EditorBlock } from './editorModel';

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
  const notebook = note && notebooks?.find((n) => n.notebook.id === note.notebookId);
  const trashed = !!note && note.trashedAt !== null;
  // Rola znana dopiero po wczytaniu notatki i notatników; do tego czasu nie tworzymy modelu
  const readOnly = note === undefined || notebooks === undefined ? undefined
    : trashed || (notebook?.role ?? 'viewer') === 'viewer';

  useEffect(() => {
    if (readOnly === undefined) return;
    const m = new EditorModel(repo, noteId, isNew, (file) => importFile(db, file), readOnly);
    setModel(m);
    void m.load();
    return () => void m.dispose();
  }, [noteId, isNew, readOnly]);

  // Notatka usunięta na innym urządzeniu (albo odebrano dostęp) — wracamy do listy
  useEffect(() => {
    if (note === null) onBack();
  }, [note, onBack]);

  if (!model || model.noteId !== noteId || !note || model.readOnly !== readOnly) return <div className="editor" />;
  return (
    <EditorBody model={model} note={note} notebook={notebook ?? undefined} notebooks={notebooks ?? []} trashed={trashed}
      onBack={onBack} onTrashed={onTrashed} onMessage={onMessage} onDeleted={onDeleted} />
  );
}

interface BodyProps extends Pick<Props, 'onBack' | 'onTrashed' | 'onMessage' | 'onDeleted'> {
  model: EditorModel;
  note: NoteRecord;
  notebook: NotebookItem | undefined;
  notebooks: NotebookItem[];
  trashed: boolean;
}

function EditorBody({ model, note, notebook, notebooks, trashed, onBack, onTrashed, onMessage, onDeleted }: BodyProps) {
  const readOnly = model.readOnly;
  const [moveOpen, setMoveOpen] = useState(false);
  const editable = notebook?.role !== 'viewer';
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
  const numbers = listNumbers(model.blocks);

  /** Zaznaczenie w bloku z kursorem — dla przycisków formatowania. */
  const selection = () => {
    const id = model.focusedId;
    const el = id ? document.querySelector<HTMLElement>(`[data-block-id="${id}"] .ce`) : null;
    const sel = el ? getSelection(el) : null;
    return id && sel ? { id, ...sel } : null;
  };
  const mark = (type: MarkType) => {
    const s = selection();
    if (s) model.toggleMark(s.id, type, s.start, s.end);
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
          <span className="toolbar-sep only-wide" />
          <ToolButton label="Pogrubienie (Ctrl+B)" className="only-wide" onClick={() => mark('bold')}>
            <BoldIcon />
          </ToolButton>
          <ToolButton label="Kursywa (Ctrl+I)" className="only-wide" onClick={() => mark('italic')}>
            <ItalicIcon />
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
            <button type="button" className="notebook-chip" disabled={readOnly || targets.length === 0}
              title={readOnly ? notebook.name : 'Przenieś do innego notatnika'} aria-haspopup="menu"
              onClick={() => setMoveOpen(!moveOpen)}>
              {notebook.notebook.kind === 'inbox' ? <InboxIcon size={15} /> : notebook.shared ? <UsersIcon size={15} /> : <NotebookIcon size={15} />}
              <span>{notebook.name}</span>
            </button>
            <Menu open={moveOpen} onClose={() => setMoveOpen(false)} align="right">
              <div className="menu-title">Przenieś do:</div>
              {targets.map((t) => (
                <button type="button" role="menuitem" key={t.notebook.id} onClick={() => void repo.moveNote(note.id, t.notebook.id)}>
                  {t.notebook.kind === 'inbox' ? <InboxIcon size={16} /> : <NotebookIcon size={16} />} {t.name}
                </button>
              ))}
            </Menu>
          </div>
        )}
        {!readOnly && (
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
          <span>Notatka jest w koszu{editable ? ' — usunie się na zawsze po 30 dniach.' : '.'}</span>
          {editable && (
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
        <div className="banner">Tylko do odczytu — możesz czytać notatki z notatnika „{notebook?.name}”, ale nie zmieniać.</div>
      )}
      <div
        className={`editor-scroll${dragging ? ' dragging' : ''}`}
        onDragOver={(e) => {
          if (!hasFiles(e) || readOnly) return;
          e.preventDefault();
          setDragging(true);
        }}
        onDragLeave={(e) => e.currentTarget === e.target && setDragging(false)}
        onDrop={(e) => {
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
          {model.blocks.map((b, i) => (
            <BlockView
              key={b.id}
              model={model}
              block={b}
              number={numbers[i]}
              focus={model.focus}
              placeholder={i === 0 && model.blocks.length === 1 && !readOnly ? 'Zacznij pisać…' : undefined}
              onFileErrors={fileErrors}
              readOnly={readOnly}
            />
          ))}
          <div className={`note-end${readOnly ? ' read-only' : ''}`} onClick={() => model.focusEnd()} />
        </article>
      </div>
    </div>
  );
}

function ToolButton(props: {
  label: string;
  active?: boolean;
  className?: string;
  onClick: () => void;
  children: ReactNode;
}) {
  return (
    <button type="button" className={`icon-button${props.active ? ' active' : ''} ${props.className ?? ''}`}
      title={props.label} aria-label={props.label} aria-pressed={props.active} onClick={props.onClick}>
      {props.children}
    </button>
  );
}

/** Numeracja list numerowanych: kolejne punkty na tym samym poziomie wcięcia. */
function listNumbers(blocks: EditorBlock[]): number[] {
  const counters: number[] = [];
  return blocks.map((b) => {
    if (!LIST_TYPES.has(b.type)) {
      counters.length = 0;
      return 0;
    }
    counters.length = b.indent + 1;
    if (b.type !== 'numbered') {
      counters[b.indent] = 0;
      return 0;
    }
    counters[b.indent] = (counters[b.indent] ?? 0) + 1;
    return counters[b.indent];
  });
}

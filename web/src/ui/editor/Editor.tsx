import { useLiveQuery } from 'dexie-react-hooks';
import { useEffect, useRef, useState, useSyncExternalStore, type DragEvent, type MouseEvent, type ReactNode } from 'react';
import { db, repo } from '../../container';
import { importFile } from '../../data/attachments';
import type { BlockType, MarkType } from '../../data/records';
import {
  BackIcon, BoldIcon, CheckListIcon, HeadingIcon, ItalicIcon, ListIcon, NumberedIcon, PaperclipIcon, PinIcon, TrashIcon,
} from '../icons';
import { BlockView } from './BlockView';
import { getSelection } from './dom';
import { EditorModel, LIST_TYPES, type EditorBlock } from './editorModel';

interface Props {
  noteId: string;
  isNew: boolean;
  onBack: () => void;
  onTrashed: (noteId: string) => void;
  /** Krótki komunikat dla użytkownika (np. plik za duży). */
  onMessage: (text: string) => void;
}

/** Edytor notatki: nagłówek z akcjami, pasek formatowania i bloki. */
export function Editor({ noteId, isNew, onBack, onTrashed, onMessage }: Props) {
  const [model, setModel] = useState<EditorModel | null>(null);

  useEffect(() => {
    const m = new EditorModel(repo, noteId, isNew, (file) => importFile(db, file));
    setModel(m);
    void m.load();
    return () => void m.dispose();
  }, [noteId, isNew]);

  // Notatka usunięta albo przeniesiona do kosza na innym urządzeniu — wracamy do listy
  const note = useLiveQuery(() => repo.note(noteId).then((n) => n ?? null), [noteId]);
  useEffect(() => {
    if (note === null || (note && note.trashedAt !== null)) onBack();
  }, [note, onBack]);

  if (!model || model.noteId !== noteId) return <div className="editor" />;
  return <EditorBody model={model} onBack={onBack} onTrashed={onTrashed} onMessage={onMessage} />;
}

function EditorBody({ model, onBack, onTrashed, onMessage }: { model: EditorModel } & Pick<Props, 'onBack' | 'onTrashed' | 'onMessage'>) {
  useSyncExternalStore(model.subscribe, model.getSnapshot);
  const fileInput = useRef<HTMLInputElement>(null);
  const [dragging, setDragging] = useState(false);
  const fileErrors = (errors: string[]) => errors.length > 0 && onMessage(errors.join(' '));
  const addFiles = (files: File[], afterId?: string | null) => {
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
        <div className="toolbar" role="toolbar" aria-label="Formatowanie" onMouseDown={keep}>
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
        </div>
        <div className="spacer" />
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
      </header>
      <div
        className={`editor-scroll${dragging ? ' dragging' : ''}`}
        onDragOver={(e) => {
          if (!hasFiles(e)) return;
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
          {model.blocks.map((b, i) => (
            <BlockView
              key={b.id}
              model={model}
              block={b}
              number={numbers[i]}
              focus={model.focus}
              placeholder={i === 0 && model.blocks.length === 1 ? 'Zacznij pisać…' : undefined}
              onFileErrors={fileErrors}
            />
          ))}
          <div className="note-end" onClick={() => model.focusEnd()} />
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

import { useEffect, useLayoutEffect, useRef, type KeyboardEvent } from 'react';
import type { MarkType } from '../../data/records';
import { AttachmentBlock } from './AttachmentBlock';
import { DragHandle } from './DragHandle';
import { caretOnEdgeLine, getSelection, matches, readText, render, setSelection } from './dom';
import { LIST_TYPES, type EditorBlock, type EditorModel, type FocusRequest } from './editorModel';

interface Props {
  model: EditorModel;
  block: EditorBlock;
  /** Numer w liście numerowanej. */
  number: number;
  focus: FocusRequest | null;
  placeholder?: string;
  onFileErrors: (errors: string[]) => void;
  readOnly?: boolean;
  /** Ctrl+K — okno linku dla zaznaczenia. */
  onLink?: (id: string, start: number, end: number) => void;
}

const BULLETS = ['•', '◦', '▪'];
const MARK_KEYS: Record<string, MarkType> = { b: 'bold', i: 'italic', u: 'underline' };

/** Jeden blok notatki: znacznik listy / pole wyboru i edytowalny tekst. */
export function BlockView({ model, block, number, focus, placeholder, onFileErrors, readOnly = false, onLink }: Props) {
  const ref = useRef<HTMLDivElement>(null);
  const composing = useRef(false);
  const id = block.id;

  // Model → DOM: rysujemy tylko, gdy DOM różni się od modelu (nie w trakcie składania znaków przez IME)
  useLayoutEffect(() => {
    const el = ref.current;
    if (!el || composing.current || matches(el, block.text, block.marks)) return;
    const sel = document.activeElement === el ? getSelection(el) : null;
    render(el, block.text, block.marks);
    if (sel) setSelection(el, Math.min(sel.start, block.text.length), Math.min(sel.end, block.text.length));
  });

  // Prośba o kursor (nowy blok po Enterze, połączenie bloków, skrót Markdown…)
  useLayoutEffect(() => {
    const el = ref.current;
    if (!el || !focus || focus.id !== id) return;
    if (document.activeElement !== el) el.focus({ preventScroll: true });
    const len = block.text.length;
    setSelection(el, Math.min(focus.start, len), Math.min(focus.end, len));
    el.scrollIntoView({ block: 'nearest' });
    model.consumeFocus(focus);
  }, [focus, id, model, block.text.length]);

  // Zdarzenia, których nie da się złapać w keydown (klawiatury ekranowe, menu przeglądarki)
  useEffect(() => {
    const el = ref.current;
    if (!el) return;
    const onBeforeInput = (e: InputEvent) => {
      const sel = getSelection(el);
      if (!sel) return;
      switch (e.inputType) {
        case 'insertParagraph':
        case 'insertLineBreak':
          e.preventDefault();
          if (block.type === 'code' && e.inputType === 'insertLineBreak') model.paste(id, sel.start, sel.end, '\n');
          else model.split(id, sel.start, sel.end);
          break;
        case 'deleteContentBackward':
          if (sel.start === 0 && sel.end === 0) {
            e.preventDefault();
            model.backspaceAtStart(id);
          }
          break;
        case 'historyUndo':
          e.preventDefault(); // własna historia — przeglądarkowa nie zna naszych bloków
          model.undo();
          break;
        case 'historyRedo':
          e.preventDefault();
          model.redo();
          break;
        case 'formatBold':
        case 'formatItalic':
        case 'formatUnderline':
        case 'formatStrikeThrough': {
          e.preventDefault();
          const type = { formatBold: 'bold', formatItalic: 'italic', formatUnderline: 'underline' }[
            e.inputType as 'formatBold'] as MarkType | undefined;
          model.toggleMark(id, type ?? 'strike', sel.start, sel.end);
          break;
        }
        default:
          if (e.inputType.startsWith('format')) e.preventDefault(); // kolory, czcionki — nie w tym modelu
      }
    };
    el.addEventListener('beforeinput', onBeforeInput);
    return () => el.removeEventListener('beforeinput', onBeforeInput);
  }, [model, id, block.type]);

  const syncFromDom = () => {
    const el = ref.current;
    if (!el || composing.current) return;
    const text = readText(el);
    const sel = getSelection(el);
    model.input(id, text, sel?.end ?? text.length);
  };

  const onKeyDown = (e: KeyboardEvent<HTMLDivElement>) => {
    const el = ref.current;
    if (!el || e.nativeEvent.isComposing || e.keyCode === 229) return;
    const mod = e.ctrlKey || e.metaKey;
    const sel = getSelection(el);
    if (!sel) return;
    const len = block.text.length;
    const key = e.key.toLowerCase();
    if (mod && !e.altKey && (key === 'z' || key === 'y')) {
      e.preventDefault();
      if (key === 'y' || e.shiftKey) model.redo();
      else model.undo();
      return;
    }
    if (mod && !e.altKey && !e.shiftKey && key === 'k') {
      e.preventDefault();
      onLink?.(id, sel.start, sel.end);
      return;
    }
    if (e.altKey && e.shiftKey && (e.key === 'ArrowUp' || e.key === 'ArrowDown')) {
      e.preventDefault();
      model.moveBy(id, e.key === 'ArrowUp' ? -1 : 1);
      return;
    }
    if (e.key === 'Enter' && !mod && !e.altKey) {
      e.preventDefault();
      if (block.type === 'code' && !e.shiftKey) model.paste(id, sel.start, sel.end, '\n');
      else model.split(id, sel.start, sel.end);
    } else if (e.key === 'Backspace' && !mod && !e.altKey && sel.start === 0 && sel.end === 0) {
      e.preventDefault();
      model.backspaceAtStart(id);
    } else if (e.key === 'Delete' && !mod && sel.start === len && sel.end === len) {
      e.preventDefault();
      model.deleteAtEnd(id);
    } else if (e.key === 'Tab' && LIST_TYPES.has(block.type)) {
      e.preventDefault();
      model.setIndent(id, block.indent + (e.shiftKey ? -1 : 1));
    } else if (mod && !e.altKey && !e.shiftKey && MARK_KEYS[e.key.toLowerCase()]) {
      e.preventDefault();
      model.toggleMark(id, MARK_KEYS[e.key.toLowerCase()], sel.start, sel.end);
    } else if (mod && e.shiftKey && e.key.toLowerCase() === 'x') {
      e.preventDefault();
      model.toggleMark(id, 'strike', sel.start, sel.end);
    } else if (e.key === 'ArrowUp' && !e.shiftKey && !mod && caretOnEdgeLine(el, 'first')) {
      if (model.focusSibling(id, -1)) {
        e.preventDefault();
      } else {
        // Pierwszy blok — strzałka w górę przechodzi do tytułu
        const title = document.querySelector<HTMLInputElement>('.note-title-input');
        if (title && !title.readOnly) {
          e.preventDefault();
          title.focus();
        }
      }
    } else if (e.key === 'ArrowDown' && !e.shiftKey && !mod && caretOnEdgeLine(el, 'last')) {
      if (model.focusSibling(id, 1)) e.preventDefault();
    }
  };

  const marker = (() => {
    switch (block.type) {
      case 'bullet':
        return <span className="marker">{BULLETS[block.indent % BULLETS.length]}</span>;
      case 'numbered':
        return <span className="marker number">{number}.</span>;
      case 'checkbox':
        return (
          <span className="marker" contentEditable={false}>
            <input type="checkbox" checked={block.checked} aria-label="Zrobione" disabled={readOnly}
              onChange={() => model.toggleChecked(id)} />
          </span>
        );
      default:
        return null;
    }
  })();

  if (block.type === 'divider') {
    return <div className="block block-divider" data-block-id={id}>{!readOnly && <DragHandle id={id} />}<hr /></div>;
  }
  if (block.type === 'image' || block.type === 'file') return <AttachmentBlock model={model} block={block} readOnly={readOnly} />;

  const cls = ['block', `block-${block.type}`];
  if (block.type === 'heading') cls.push(`level-${block.level ?? 1}`);
  if (block.type === 'checkbox' && block.checked) cls.push('done');
  if (block.conflictOf) cls.push('conflict');

  return (
    <div className={cls.join(' ')} data-block-id={id} style={{ paddingLeft: block.indent * 24 }}>
      {block.conflictOf && (
        <div className="conflict-label" contentEditable={false}>
          Wersja z innego urządzenia — połącz teksty, a potem
          {!readOnly && <button type="button" onClick={() => model.resolveConflict(id)}>zachowaj jako zwykły tekst</button>}
        </div>
      )}
      <div className="block-row">
        {!readOnly && <DragHandle id={id} />}
        {marker}
        <div
          ref={ref}
          className={`ce${block.text.length === 0 ? ' empty' : ''}`}
          contentEditable={!readOnly}
          suppressContentEditableWarning
          spellCheck
          role="textbox"
          aria-multiline="false"
          data-placeholder={placeholder}
          onInput={(e) => !(e.nativeEvent as InputEvent).isComposing && syncFromDom()}
          onCompositionStart={(e) => {
            composing.current = true;
            e.currentTarget.classList.add('composing');
          }}
          onCompositionEnd={(e) => {
            composing.current = false;
            e.currentTarget.classList.remove('composing');
            syncFromDom();
          }}
          onKeyDown={onKeyDown}
          onPaste={(e) => {
            e.preventDefault();
            // Wklejone zdjęcie (np. zrzut ekranu) albo pliki → nowe bloki za tym
            const files = [...e.clipboardData.files];
            if (files.length > 0) return void model.addFiles(files, id).then(onFileErrors);
            const el = ref.current;
            const sel = el && getSelection(el);
            if (sel) model.paste(id, sel.start, sel.end, e.clipboardData.getData('text/plain'));
          }}
          onDrop={(e) => e.preventDefault()}
          onFocus={() => model.onFocus(id)}
          onBlur={() => model.onBlur(id)}
          onSelect={() => {
            const el = ref.current;
            const sel = el && getSelection(el);
            if (sel) model.selectionMoved(id, sel.start);
          }}
          onClick={(e) => {
            const href = (e.target as HTMLElement).closest<HTMLElement>('[data-href]')?.dataset.href;
            // Ctrl+klik (w trybie tylko do odczytu — zwykłe kliknięcie) otwiera link
            if (href && (e.ctrlKey || e.metaKey || readOnly) && /^https?:\/\//i.test(href)) window.open(href, '_blank', 'noopener');
          }}
        />
      </div>
    </div>
  );
}


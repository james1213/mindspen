import { useLayoutEffect, useRef } from 'react';
import { AttachmentBlock } from './AttachmentBlock';
import { DragHandle } from './DragHandle';
import { getSelection, matches, render, setSelection } from './dom';
import type { EditorBlock, EditorModel } from './editorModel';

/** Atrybuty elementu, który przesuwa się w całości (linia poza blokiem albo cały blok) — dla przeciągania. */
export interface UnitProps {
  'data-unit': '';
  'data-first': string;
  'data-last': string;
  className?: string;
}

interface Props {
  model: EditorModel;
  block: EditorBlock;
  /** Numer w liście numerowanej. */
  number: number;
  placeholder?: string;
  readOnly?: boolean;
  /** Uchwyt do przeciągania tej linii. */
  handle: boolean;
  /** Linia sama jest jednostką przeciągania (nie należy do bloku). */
  unit?: UnitProps;
}

const BULLETS = ['•', '◦', '▪'];

/**
 * Jedna linia notatki: znacznik listy / pole wyboru i tekst. Linia nie jest osobnym polem edycji — cała
 * notatka to jedno pole (NoteDocument), dzięki czemu zaznaczanie działa przez wiele linii.
 */
export function BlockView({ model, block, number, placeholder, readOnly = false, handle, unit }: Props) {
  const ref = useRef<HTMLDivElement>(null);
  const id = block.id;

  // Model → DOM: rysujemy tylko, gdy DOM różni się od modelu (nie w trakcie składania znaków przez IME)
  useLayoutEffect(() => {
    const el = ref.current;
    if (!el || (model.composing && model.focusedId === id) || matches(el, block.text, block.marks)) return;
    const sel = getSelection(el); // tylko gdy zaznaczenie jest całe w tej linii
    render(el, block.text, block.marks);
    if (sel) setSelection(el, Math.min(sel.start, block.text.length), Math.min(sel.end, block.text.length));
  });

  const marker = (() => {
    switch (block.type) {
      case 'bullet':
        return <span className="marker" contentEditable={false}>{BULLETS[block.indent % BULLETS.length]}</span>;
      case 'numbered':
        return <span className="marker number" contentEditable={false}>{number}.</span>;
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

  const dragHandle = handle && !readOnly ? <DragHandle ids={[id]} /> : null;

  if (block.type === 'divider') {
    return (
      <div {...unit} className={`block block-divider ${unit?.className ?? ''}`} data-block-id={id} contentEditable={false}>
        {dragHandle}<hr />
      </div>
    );
  }
  if (block.type === 'image' || block.type === 'file') {
    return <AttachmentBlock model={model} block={block} readOnly={readOnly} unit={unit} handle={handle} />;
  }

  const cls = ['block', `block-${block.type}`];
  if (block.type === 'heading') cls.push(`level-${block.level ?? 1}`);
  if (block.type === 'checkbox' && block.checked) cls.push('done');
  if (block.conflictOf) cls.push('conflict');
  if (unit?.className) cls.push(unit.className);

  return (
    <div {...unit} className={cls.join(' ')} data-block-id={id} style={{ paddingLeft: block.indent * 24 }}>
      {block.conflictOf && (
        <div className="conflict-label" contentEditable={false}>
          Wersja z innego urządzenia — połącz teksty, a potem
          {!readOnly && <button type="button" onClick={() => model.resolveConflict(id)}>zachowaj jako zwykły tekst</button>}
        </div>
      )}
      <div className="block-row">
        {dragHandle}
        {marker}
        <div ref={ref} className={`ce${block.text.length === 0 ? ' empty' : ''}`} data-placeholder={placeholder} />
      </div>
    </div>
  );
}

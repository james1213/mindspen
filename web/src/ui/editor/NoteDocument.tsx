import { useEffect, useLayoutEffect, useRef, useState, type KeyboardEvent } from 'react';
import type { MarkType } from '../../data/records';
import { openExternal } from '../../platform';
import { pressedAction, pressedCombo } from '../../shortcuts';
import { BlockView, type UnitProps } from './BlockView';
import { DragHandle } from './DragHandle';
import {
  caretOnEdgeLine, docRange, getDocSelection, lineText, readText, setDocSelection, setSelection, type DocSelection,
} from './dom';
import { LIST_TYPES, NON_TEXT_TYPES, type EditorBlock, type EditorModel } from './editorModel';

/** Tryb edytora: ciągły tekst (przesuwa się tylko zaznaczone bloki) albo każda linia osobno. */
export type EditorMode = 'text' | 'lines';

/** Miejsce upuszczenia przy przeciąganiu: przed albo za jednostką, która zaczyna się od `first`. */
export interface DropTarget {
  first: string;
  after: boolean;
}

interface Props {
  model: EditorModel;
  mode: EditorMode;
  readOnly: boolean;
  drop: DropTarget | null;
  onFileErrors: (errors: string[]) => void;
  /** Skrót „Link” — okno linku dla zaznaczenia. */
  onLink: (r: DocSelection) => void;
}

/** Skróty, na które przeglądarka reaguje sama — po zmianie na inny stary nie może już nic robić. */
const BROWSER_KEYS = new Set(['Ctrl+B', 'Ctrl+I', 'Ctrl+U', 'Ctrl+Z', 'Ctrl+Y', 'Ctrl+Shift+Z']);
const FORMAT_INPUTS: Record<string, MarkType> = {
  formatBold: 'bold', formatItalic: 'italic', formatUnderline: 'underline', formatStrikeThrough: 'strike',
};

/**
 * Treść notatki jako jedno pole edycji. W modelu każda linia to osobny element (tak je synchronizujemy), ale
 * użytkownik widzi zwykły ciągły tekst: zaznacza, kasuje, kopiuje i formatuje przez wiele linii naraz.
 * Pisanie wewnątrz jednej linii robi przeglądarka (także IME), a wszystko, co przekracza granicę linii
 * (Enter, kasowanie zaznaczenia przez kilka linii, wklejanie), robi model.
 */
export function NoteDocument({ model, mode, readOnly, drop, onFileErrors, onLink }: Props) {
  const root = useRef<HTMLDivElement>(null);
  // Gdy przeglądarka mimo wszystko zmieni układ linii, rysujemy całą notatkę od nowa z modelu
  const [epoch, setEpoch] = useState(0);
  const focus = model.focus;
  const numbers = listNumbers(model.blocks);

  const selection = () => (root.current ? getDocSelection(root.current) : null);

  // Prośba o kursor (Enter, połączenie linii, Cofnij…) — po narysowaniu linii
  useLayoutEffect(() => {
    const el = root.current;
    if (!el || !focus) return;
    const line = lineText(el, focus.id);
    if (!line) return;
    if (document.activeElement !== el) el.focus({ preventScroll: true });
    setDocSelection(el, focus.id, focus.start, focus.endId ?? focus.id, focus.end);
    line.closest('[data-block-id]')?.scrollIntoView({ block: 'nearest' });
    model.consumeFocus(focus);
  }, [focus, model, epoch]);

  // Kursor przeszedł do innej linii — pasek narzędzi pokazuje jej stan; kursor przy znaczniku listy → do tekstu
  useEffect(() => {
    const onSelectionChange = () => {
      const el = root.current;
      const sel = document.getSelection();
      if (!el || !sel || sel.rangeCount === 0 || !el.contains(sel.anchorNode)) return;
      const r = getDocSelection(el);
      if (!r) return;
      const line = lineText(el, r.startId);
      if (sel.isCollapsed && line && sel.anchorNode && !line.contains(sel.anchorNode) && !readOnly) {
        setSelection(line, r.start);
        return;
      }
      model.caretIn(r.startId, r.start);
    };
    document.addEventListener('selectionchange', onSelectionChange);
    return () => document.removeEventListener('selectionchange', onSelectionChange);
  }, [model, readOnly]);

  // Zdarzenia, których nie da się złapać w keydown (klawiatury ekranowe, menu przeglądarki, autokorekta)
  useEffect(() => {
    const el = root.current;
    if (!el || readOnly) return;
    const onBeforeInput = (e: InputEvent) => {
      const t = e.inputType;
      if (t === 'historyUndo' || t === 'historyRedo') {
        e.preventDefault(); // własna historia — przeglądarkowa nie zna naszych linii
        if (t === 'historyUndo') model.undo();
        else model.redo();
        return;
      }
      const r = getDocSelection(el);
      if (!r) return;
      if (t.startsWith('format')) {
        e.preventDefault();
        if (FORMAT_INPUTS[t]) model.toggleMarkRange(r, FORMAT_INPUTS[t]);
        return;
      }
      if (t === 'insertCompositionText' || t === 'insertFromComposition') return; // nie da się przerwać
      if (t === 'insertFromDrop' || t === 'deleteByDrag') {
        e.preventDefault();
        return;
      }
      if (r.startId !== r.endId) {
        e.preventDefault();
        if (t === 'insertParagraph' || t === 'insertLineBreak') model.replaceRange(r, '\n');
        else if (t.startsWith('insert')) model.replaceRange(r, e.data ?? e.dataTransfer?.getData('text/plain') ?? '');
        else if (t.startsWith('delete')) model.deleteRange(r);
        return;
      }
      const b = model.block(r.startId);
      if (!b) return;
      if (t === 'insertParagraph' || t === 'insertLineBreak') {
        e.preventDefault();
        if (b.type === 'code' && t === 'insertLineBreak') model.paste(b.id, r.start, r.end, '\n');
        else model.split(b.id, r.start, r.end);
        return;
      }
      if (t.startsWith('delete')) {
        if (r.start === r.end && t.endsWith('Backward') && r.start === 0) {
          e.preventDefault();
          model.backspaceAtStart(b.id);
          return;
        }
        if (r.start === r.end && t.endsWith('Forward') && r.start === b.text.length) {
          e.preventDefault();
          model.deleteAtEnd(b.id);
          return;
        }
        // Przeglądarka chce usunąć więcej niż tę linię (np. Ctrl+Backspace) — robimy to sami
        const target = e.getTargetRanges()[0];
        const tr = target && docRange(el, target);
        if (tr && tr.startId !== tr.endId) {
          e.preventDefault();
          model.deleteRange(tr);
        }
      }
    };
    el.addEventListener('beforeinput', onBeforeInput);
    return () => el.removeEventListener('beforeinput', onBeforeInput);
  }, [model, readOnly, epoch]);

  /** Tekst linii z kursorem z DOM do modelu (po pisaniu przez przeglądarkę). */
  const syncFromDom = () => {
    const el = root.current;
    if (!el || model.composing) return;
    // Przeglądarka zmieniła układ linii (tego nie przewidujemy) — rysujemy całość od nowa z modelu
    if (el.querySelectorAll('[data-block-id]').length !== model.blocks.length || hasStrayNodes(el)) {
      const r = getDocSelection(el);
      setEpoch((x) => x + 1);
      if (r) model.focusAt(r.startId, r.start);
      return;
    }
    const r = getDocSelection(el);
    if (!r) return;
    const line = lineText(el, r.startId);
    if (!line) return;
    model.input(r.startId, readText(line), r.end);
  };

  const onKeyDown = (e: KeyboardEvent<HTMLDivElement>) => {
    if (readOnly || e.nativeEvent.isComposing || e.keyCode === 229) return;
    const r = selection();
    if (!r) return;
    const mod = e.ctrlKey || e.metaKey;
    const cross = r.startId !== r.endId;
    const b = model.block(r.startId);
    if (!b) return;
    const action = pressedAction(e);
    if (action && action !== 'newNote') { // nową notatkę obsługuje MainScreen
      const indent = action === 'indent' || action === 'outdent';
      if (indent && !LIST_TYPES.has(b.type)) return; // Tab poza listą przechodzi dalej, jak wszędzie
      e.preventDefault();
      if (indent) model.setIndent(b.id, b.indent + (action === 'indent' ? 1 : -1));
      else if (action === 'undo') model.undo();
      else if (action === 'redo') model.redo();
      else if (action === 'link') onLink(r);
      else if (action === 'moveUp' || action === 'moveDown') model.moveBy(r.startId, action === 'moveUp' ? -1 : 1);
      else model.toggleMarkRange(r, action);
    } else if (BROWSER_KEYS.has(pressedCombo(e) ?? '')) {
      e.preventDefault();
    } else if (e.key === 'Enter' && !mod && !e.altKey) {
      e.preventDefault();
      if (cross) model.replaceRange(r, '\n');
      else if (b.type === 'code' && !e.shiftKey) model.paste(b.id, r.start, r.end, '\n');
      else model.split(b.id, r.start, r.end);
    } else if ((e.key === 'Backspace' || e.key === 'Delete') && cross) {
      e.preventDefault();
      model.deleteRange(r);
    } else if (e.key === 'Backspace' && !mod && !e.altKey && r.start === 0 && r.end === 0) {
      e.preventDefault();
      model.backspaceAtStart(b.id);
    } else if (e.key === 'Delete' && !mod && r.start === b.text.length && r.end === r.start) {
      e.preventDefault();
      model.deleteAtEnd(b.id);
    } else if (e.key === 'ArrowUp' && !e.shiftKey && !mod) {
      // Pierwsza linia notatki — strzałka w górę przechodzi do tytułu
      const first = model.blocks.find((x) => !NON_TEXT_TYPES.has(x.type));
      const line = root.current && lineText(root.current, b.id);
      const title = document.querySelector<HTMLInputElement>('.note-title-input');
      if (first?.id === b.id && line && caretOnEdgeLine(line, 'first') && title && !title.readOnly) {
        e.preventDefault();
        title.focus();
      }
    }
  };

  // Linie w kolejności, z blokami (grupami) jako ramkami
  const units = groupUnits(model.blocks);
  const only = model.blocks.length === 1 && !readOnly;
  const unitProps = (first: string, last: string): UnitProps => ({
    'data-unit': '', 'data-first': first, 'data-last': last,
    className: drop?.first === first ? (drop.after ? 'drop-after' : 'drop-before') : undefined,
  });
  const line = (b: EditorBlock, unit?: UnitProps) => (
    <BlockView key={b.id} model={model} block={b} number={numbers.get(b.id) ?? 0} readOnly={readOnly} unit={unit}
      placeholder={only ? 'Zacznij pisać…' : undefined}
      handle={!!unit && (mode === 'lines' || NON_TEXT_TYPES.has(b.type))} />
  );

  return (
    <div
      key={epoch}
      ref={root}
      className="doc"
      contentEditable={!readOnly}
      suppressContentEditableWarning
      spellCheck
      role="textbox"
      aria-multiline="true"
      aria-label="Treść notatki"
      onInput={(e) => !(e.nativeEvent as InputEvent).isComposing && syncFromDom()}
      onCompositionStart={() => {
        model.composing = true;
        root.current?.classList.add('composing');
      }}
      onCompositionEnd={() => {
        model.composing = false;
        root.current?.classList.remove('composing');
        syncFromDom();
      }}
      onKeyDown={onKeyDown}
      onBlur={() => model.focusedId && model.onBlur(model.focusedId)}
      onCopy={(e) => {
        const r = selection();
        if (!r || r.startId === r.endId) return; // w jednej linii — zwykłe kopiowanie przeglądarki
        e.preventDefault();
        e.clipboardData.setData('text/plain', model.textOf(r));
      }}
      onCut={(e) => {
        const r = selection();
        if (!r || readOnly) return;
        e.preventDefault();
        e.clipboardData.setData('text/plain', model.textOf(r));
        model.deleteRange(r);
      }}
      onPaste={(e) => {
        e.preventDefault();
        if (readOnly) return;
        const r = selection();
        // Wklejone zdjęcie (np. zrzut ekranu) albo pliki → nowe linie za kursorem
        const files = [...e.clipboardData.files];
        if (files.length > 0) return void model.addFiles(files, r?.endId ?? model.focusedId).then(onFileErrors);
        if (r) model.replaceRange(r, e.clipboardData.getData('text/plain').replace(/\r\n?/g, '\n'));
      }}
      onDrop={(e) => {
        // Przenoszenie zaznaczonego tekstu myszą wyłączone; pliki i linie obsługuje Editor
        if (![...e.dataTransfer.types].includes('Files')) e.preventDefault();
      }}
      onClick={(e) => {
        const href = (e.target as HTMLElement).closest<HTMLElement>('[data-href]')?.dataset.href;
        // Ctrl+klik (w trybie tylko do odczytu — zwykłe kliknięcie) otwiera link
        if (href && (e.ctrlKey || e.metaKey || readOnly) && /^https?:\/\//i.test(href)) openExternal(href);
      }}
    >
      {units.map((u) => {
        const first = u.blocks[0].id;
        const last = u.blocks[u.blocks.length - 1].id;
        if (!u.groupId) return line(u.blocks[0], unitProps(first, last));
        const p = unitProps(first, last);
        return (
          <div key={`g:${u.groupId}`} {...p} className={`group ${p.className ?? ''}`}>
            {!readOnly && <DragHandle ids={u.blocks.map((b) => b.id)} />}
            {u.blocks.map((b) => line(b))}
          </div>
        );
      })}
    </div>
  );
}

/** Kolejne linie z tym samym groupId to jeden blok; pozostałe linie — każda osobno. */
function groupUnits(blocks: EditorBlock[]): { groupId: string | null; blocks: EditorBlock[] }[] {
  const out: { groupId: string | null; blocks: EditorBlock[] }[] = [];
  for (const b of blocks) {
    const prev = out[out.length - 1];
    if (b.groupId && prev?.groupId === b.groupId) prev.blocks.push(b);
    else out.push({ groupId: b.groupId, blocks: [b] });
  }
  return out;
}

/** Węzły, których nie narysowaliśmy (tekst wpisany przez przeglądarkę poza linią). */
function hasStrayNodes(root: HTMLElement): boolean {
  const ok = (n: Node) => n instanceof HTMLElement && (n.hasAttribute('data-unit') || n.classList.contains('drag-handle'));
  for (const n of root.childNodes) {
    if (!ok(n)) return true;
    if (n instanceof HTMLElement && n.classList.contains('group')) {
      for (const c of n.childNodes) if (!(c instanceof HTMLElement && (c.dataset.blockId || c.classList.contains('drag-handle')))) return true;
    }
  }
  return false;
}

/** Numeracja list numerowanych: kolejne punkty na tym samym poziomie wcięcia. */
function listNumbers(blocks: EditorBlock[]): Map<string, number> {
  const counters: number[] = [];
  const out = new Map<string, number>();
  for (const b of blocks) {
    if (!LIST_TYPES.has(b.type)) {
      counters.length = 0;
      continue;
    }
    counters.length = b.indent + 1;
    if (b.type !== 'numbered') {
      counters[b.indent] = 0;
      continue;
    }
    counters[b.indent] = (counters[b.indent] ?? 0) + 1;
    out.set(b.id, counters[b.indent]);
  }
  return out;
}

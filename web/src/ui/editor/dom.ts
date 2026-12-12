import { segments } from '../../core/marks';
import type { Mark } from '../../data/records';

/*
 * Pole tekstowe bloku to element contenteditable, którego zawartość rysujemy sami z (tekst, formatowanie).
 * Przeglądarka zmienia DOM przy pisaniu, my odczytujemy z niego tekst i — gdy trzeba — rysujemy go od nowa,
 * zachowując kursor. Pozycje liczymy w jednostkach UTF-16, tak jak `marks` w kontrakcie API.
 */

const MARK_CLASS: Record<string, string> = {
  bold: 'm-bold', italic: 'm-italic', underline: 'm-underline', strike: 'm-strike', code: 'm-code',
  highlight: 'm-highlight', link: 'm-link',
};

/** Klasy CSS odcinka; kolor, czcionka i rozmiar jako np. m-color-red, m-font-serif, m-size-large. */
function classesFor(marks: Mark[]): string {
  return [...new Set(marks.map((m) => (m.value ? `m-${m.type}-${m.value}` : MARK_CLASS[m.type])).filter(Boolean))].sort().join(' ');
}

const BLOCK_TAGS = new Set(['DIV', 'P', 'LI', 'H1', 'H2', 'H3', 'H4', 'H5', 'H6', 'BLOCKQUOTE', 'PRE']);

/** Rysuje tekst z formatowaniem. Pusty tekst = <br>, żeby kursor miał wysokość linii. */
export function render(el: HTMLElement, text: string, marks: Mark[]) {
  const nodes: Node[] = [];
  for (const seg of segments(text, marks)) {
    if (seg.marks.length === 0) {
      nodes.push(document.createTextNode(seg.text));
      continue;
    }
    const span = document.createElement('span');
    span.className = classesFor(seg.marks);
    const link = seg.marks.find((m) => m.type === 'link');
    if (link?.href) {
      span.dataset.href = link.href;
      span.title = `${link.href} (Ctrl+klik — otwórz)`;
    }
    span.textContent = seg.text;
    nodes.push(span);
  }
  if (text.length === 0 || text.endsWith('\n')) nodes.push(document.createElement('br'));
  el.replaceChildren(...nodes);
}

/** Czy DOM wygląda dokładnie tak, jak narysowałby go `render` (wtedy nie trzeba rysować od nowa). */
export function matches(el: HTMLElement, text: string, marks: Mark[]): boolean {
  const segs = segments(text, marks);
  const kids = [...el.childNodes].filter((n) => !(n.nodeType === Node.TEXT_NODE && n.textContent === ''));
  const trailingBr = text.length === 0 || text.endsWith('\n');
  if (kids.length !== segs.length + (trailingBr ? 1 : 0)) return false;
  for (let i = 0; i < segs.length; i++) {
    const n = kids[i];
    const seg = segs[i];
    if (seg.marks.length === 0) {
      if (n.nodeType !== Node.TEXT_NODE || n.textContent !== seg.text) return false;
    } else {
      const cls = classesFor(seg.marks);
      if (!(n instanceof HTMLSpanElement) || n.className !== cls || n.textContent !== seg.text) return false;
      if (n.childNodes.length !== 1 || n.firstChild?.nodeType !== Node.TEXT_NODE) return false;
    }
  }
  return !trailingBr || (kids[kids.length - 1] as Element).nodeName === 'BR';
}

/** Tekst z DOM: <br> i wstawione przez przeglądarkę <div> to nowe linie (końcowy <br> — nie). */
export function readText(el: HTMLElement): string {
  let out = '';
  const walk = (node: Node, isRoot: boolean) => {
    node.childNodes.forEach((child, i) => {
      if (child.nodeType === Node.TEXT_NODE) {
        out += child.textContent ?? '';
      } else if (child.nodeName === 'BR') {
        // Końcowy <br> tylko podtrzymuje wysokość ostatniej (pustej) linii
        const last = i === node.childNodes.length - 1;
        if (!(last && isRoot)) out += '\n';
      } else if (BLOCK_TAGS.has(child.nodeName)) {
        if (out.length > 0 && !out.endsWith('\n')) out += '\n';
        walk(child, true);
      } else {
        walk(child, false);
      }
    });
  };
  walk(el, true);
  return out;
}

/** Długość tekstu przed punktem (węzeł, przesunięcie) wewnątrz elementu. */
function offsetOf(el: HTMLElement, node: Node, offset: number): number {
  const range = document.createRange();
  range.setStart(el, 0);
  range.setEnd(node, offset);
  const frag = range.cloneContents();
  const box = document.createElement('div');
  box.append(frag);
  return readText(box).length;
}

/** Zaznaczenie w elemencie jako [start, end) albo null, gdy kursor jest gdzie indziej. */
export function getSelection(el: HTMLElement): { start: number; end: number } | null {
  const sel = document.getSelection();
  if (!sel || sel.rangeCount === 0) return null;
  const r = sel.getRangeAt(0);
  if (!el.contains(r.startContainer) || !el.contains(r.endContainer)) return null;
  const start = offsetOf(el, r.startContainer, r.startOffset);
  const end = r.collapsed ? start : offsetOf(el, r.endContainer, r.endOffset);
  return { start, end };
}

/** Punkt w DOM dla pozycji w tekście. */
function pointAt(el: HTMLElement, pos: number): [Node, number] {
  const walker = document.createTreeWalker(el, NodeFilter.SHOW_TEXT);
  let left = pos;
  let last: Text | null = null;
  for (let n = walker.nextNode() as Text | null; n; n = walker.nextNode() as Text | null) {
    const len = n.data.length;
    if (left <= len) return [n, left];
    left -= len;
    last = n;
  }
  return last ? [last, last.data.length] : [el, 0];
}

export function setSelection(el: HTMLElement, start: number, end: number = start) {
  const sel = document.getSelection();
  if (!sel) return;
  const range = document.createRange();
  const [sn, so] = pointAt(el, start);
  range.setStart(sn, so);
  if (end !== start) {
    const [en, eo] = pointAt(el, end);
    range.setEnd(en, eo);
  } else {
    range.collapse(true);
  }
  sel.removeAllRanges();
  sel.addRange(range);
}

/** Czy kursor jest w pierwszej / ostatniej linii elementu (do strzałek góra/dół między blokami). */
export function caretOnEdgeLine(el: HTMLElement, edge: 'first' | 'last'): boolean {
  const sel = document.getSelection();
  if (!sel || sel.rangeCount === 0) return true;
  const r = sel.getRangeAt(0).cloneRange();
  r.collapse(edge === 'first');
  let rect = r.getClientRects()[0];
  if (!rect) {
    // pusty blok albo kursor na granicy — bez prostokąta; wtedy decyduje sama pozycja w tekście
    const s = getSelection(el);
    const len = readText(el).length;
    return !s || (edge === 'first' ? s.start === 0 || len === 0 : s.end === len);
  }
  const box = el.getBoundingClientRect();
  const lineHeight = parseFloat(getComputedStyle(el).lineHeight) || 20;
  return edge === 'first' ? rect.top - box.top < lineHeight * 0.8 : box.bottom - rect.bottom < lineHeight * 0.8;
}

/*
 * Cała notatka to jeden element contenteditable (.doc) z liniami [data-block-id] w środku. Zaznaczenie może
 * obejmować kilka linii; poniżej zamiana punktów DOM na (linia, pozycja w jej tekście) i z powrotem.
 */

export interface DocSelection {
  startId: string;
  start: number;
  endId: string;
  end: number;
}

/** Element całej notatki. */
export const docRoot = () => document.querySelector<HTMLElement>('.doc');

/** Pole tekstu linii. */
export const lineText = (root: ParentNode, id: string) => root.querySelector<HTMLElement>(`[data-block-id="${id}"] .ce`);

function toDocPoint(root: HTMLElement, node: Node, offset: number): { id: string; offset: number } | null {
  const el = node instanceof Element ? node : node.parentElement;
  const block = el?.closest<HTMLElement>('[data-block-id]');
  const probe = document.createRange();
  probe.setStart(node, offset);
  probe.collapse(true);
  if (!block || !root.contains(block)) {
    // Punkt między liniami (w samej notatce albo w ramce bloku): najbliższa linia za nim, a na końcu — ostatnia
    const blocks = [...root.querySelectorAll<HTMLElement>('[data-block-id]')];
    const next = blocks.find((b) => probe.comparePoint(b, 0) >= 0);
    if (next) return { id: next.dataset.blockId!, offset: 0 };
    const last = blocks[blocks.length - 1];
    if (!last) return null;
    const ce = last.querySelector<HTMLElement>('.ce');
    return { id: last.dataset.blockId!, offset: ce ? readText(ce).length : 0 };
  }
  const id = block.dataset.blockId!;
  const ce = block.querySelector<HTMLElement>('.ce');
  if (!ce) return { id, offset: 0 }; // zdjęcie, plik, kreska
  if (ce.contains(node)) return { id, offset: offsetOf(ce, node, offset) };
  // Znacznik listy / uchwyt (przed tekstem) albo coś za tekstem
  return { id, offset: probe.comparePoint(ce, 0) >= 0 ? 0 : readText(ce).length };
}

/** Zakres DOM jako zaznaczenie w notatce. */
export function docRange(root: HTMLElement, r: AbstractRange): DocSelection | null {
  if (!root.contains(r.startContainer) || !root.contains(r.endContainer)) return null;
  const a = toDocPoint(root, r.startContainer, r.startOffset);
  const b = r.collapsed ? a : toDocPoint(root, r.endContainer, r.endOffset);
  if (!a || !b) return null;
  return { startId: a.id, start: a.offset, endId: b.id, end: b.offset };
}

/** Bieżące zaznaczenie w notatce albo null, gdy kursor jest gdzie indziej. */
export function getDocSelection(root: HTMLElement): DocSelection | null {
  const sel = document.getSelection();
  if (!sel || sel.rangeCount === 0) return null;
  return docRange(root, sel.getRangeAt(0));
}

export function setDocSelection(root: HTMLElement, startId: string, start: number, endId: string, end: number) {
  const a = lineText(root, startId);
  const b = lineText(root, endId);
  const sel = document.getSelection();
  if (!a || !b || !sel) return;
  const range = document.createRange();
  const [sn, so] = pointAt(a, Math.min(start, readText(a).length));
  range.setStart(sn, so);
  const [en, eo] = pointAt(b, Math.min(end, readText(b).length));
  range.setEnd(en, eo);
  sel.removeAllRanges();
  sel.addRange(range);
}

import { MARK_VALUES, type Mark, type MarkType } from '../data/records';

/*
 * Formatowanie w tekście — api/README.md, rozdział 4. Indeksy w jednostkach UTF-16 (tak liczy JavaScript),
 * zakres [start, end). Te same reguły co TextEdits.kt na Androidzie.
 */

/** Przesuwa zakresy formatowania po edycji tekstu. */
export function adjustMarks(old: string, next: string, marks: Mark[]): Mark[] {
  if (marks.length === 0 || old === next) return marks;
  let prefix = 0;
  const maxPrefix = Math.min(old.length, next.length);
  while (prefix < maxPrefix && old[prefix] === next[prefix]) prefix++;
  let suffix = 0;
  while (
    suffix < old.length - prefix &&
    suffix < next.length - prefix &&
    old[old.length - 1 - suffix] === next[next.length - 1 - suffix]
  )
    suffix++;
  const oldChangeEnd = old.length - suffix;
  const delta = next.length - old.length;
  const inserted = next.length - suffix - prefix;
  // Tekst wpisany tuż przed zakresem go przesuwa, wpisany tuż za nim — nie rozszerza go.
  const mapStart = (pos: number) => (pos < prefix ? pos : pos >= oldChangeEnd ? pos + delta : prefix + inserted);
  const mapEnd = (pos: number) => (pos <= prefix ? pos : pos >= oldChangeEnd ? pos + delta : prefix);
  return marks
    .map((m) => ({ ...m, start: mapStart(m.start), end: mapEnd(m.end) }))
    .filter((m) => m.end > m.start && m.start >= 0 && m.end <= next.length);
}

/** Dzieli formatowanie przy podziale bloku w miejscu `at`: część przed i część po (liczona od zera). */
export function splitMarks(marks: Mark[], at: number): [Mark[], Mark[]] {
  const before = marks.filter((m) => m.start < at).map((m) => ({ ...m, end: Math.min(m.end, at) }));
  const after = marks
    .filter((m) => m.end > at)
    .map((m) => ({ ...m, start: Math.max(m.start, at) - at, end: m.end - at }));
  return [before.filter((m) => m.end > m.start), after.filter((m) => m.end > m.start)];
}

/** Przesuwa wszystkie zakresy o `by` (np. przy łączeniu bloków). */
export function shiftMarks(marks: Mark[], by: number): Mark[] {
  return marks.map((m) => ({ ...m, start: m.start + by, end: m.end + by }));
}

const sameKind = (a: Mark, b: Mark) =>
  a.type === b.type && (a.href ?? null) === (b.href ?? null) && (a.value ?? null) === (b.value ?? null);

const hasValue = (t: MarkType) => t in MARK_VALUES;

/**
 * Normalizacja przed zapisem: bez pustych zakresów, zakresy tego samego rodzaju scalone
 * (także stykające się), lista posortowana po (start, end, type).
 */
export function normalizeMarks(marks: Mark[]): Mark[] {
  const sorted = marks
    .filter((m) => m.end > m.start)
    .map((m) => (m.type === 'link' ? { type: m.type, start: m.start, end: m.end, href: m.href }
      : hasValue(m.type) ? { type: m.type, start: m.start, end: m.end, value: m.value }
        : { type: m.type, start: m.start, end: m.end }))
    .sort((a, b) => a.start - b.start || a.end - b.end || cmp(a.type, b.type));
  const out: Mark[] = [];
  for (const m of sorted) {
    const prev = out.findLast((o) => sameKind(o, m) && o.end >= m.start);
    if (prev) prev.end = Math.max(prev.end, m.end);
    else out.push(m);
  }
  return out.sort((a, b) => a.start - b.start || a.end - b.end || cmp(a.type, b.type));
}

const cmp = (a: string, b: string) => (a < b ? -1 : a > b ? 1 : 0);

/** Czy cały zakres [start, end) ma już dane formatowanie. */
export function hasMark(marks: Mark[], type: MarkType, start: number, end: number): boolean {
  if (end <= start) return false;
  let pos = start;
  for (const m of normalizeMarks(marks.filter((x) => x.type === type))) {
    if (m.start <= pos && m.end > pos) pos = m.end;
    if (pos >= end) return true;
  }
  return false;
}

/** Ctrl+B i podobne: włącza formatowanie na zaznaczeniu albo je zdejmuje, gdy całe już je ma. */
export function toggleMark(marks: Mark[], type: MarkType, start: number, end: number): Mark[] {
  if (end <= start) return marks;
  if (!hasMark(marks, type, start, end)) return normalizeMarks([...marks, { type, start, end }]);
  const out: Mark[] = [];
  for (const m of marks) {
    if (m.type !== type || m.end <= start || m.start >= end) {
      out.push(m);
      continue;
    }
    if (m.start < start) out.push({ ...m, end: start });
    if (m.end > end) out.push({ ...m, start: end });
  }
  return normalizeMarks(out);
}

/**
 * Kolor / czcionka / rozmiar na zakresie: zastępuje dotychczasową wartość tego rodzaju, `value` = null — zdejmuje.
 */
export function setMarkValue(marks: Mark[], type: MarkType, start: number, end: number, value: string | null): Mark[] {
  if (end <= start) return marks;
  const out: Mark[] = [];
  for (const m of marks) {
    if (m.type !== type || m.end <= start || m.start >= end) {
      out.push(m);
      continue;
    }
    if (m.start < start) out.push({ ...m, end: start });
    if (m.end > end) out.push({ ...m, start: end });
  }
  if (value) out.push(type === 'link' ? { type, start, end, href: value } : { type, start, end, value });
  return normalizeMarks(out);
}

/** Wartość danego rodzaju na całym zakresie (jednakowa) albo null. */
export function valueOn(marks: Mark[], type: MarkType, start: number, end: number): string | null {
  const m = marks.find((x) => x.type === type && x.start <= start && x.end >= Math.max(end, start + 1));
  return m?.value ?? null;
}

/** Dzieli tekst na odcinki o jednakowym formatowaniu (do rysowania). */
export function segments(text: string, marks: Mark[]): { text: string; marks: Mark[] }[] {
  const cuts = new Set<number>([0, text.length]);
  for (const m of marks) {
    cuts.add(Math.max(0, Math.min(text.length, m.start)));
    cuts.add(Math.max(0, Math.min(text.length, m.end)));
  }
  const points = [...cuts].sort((a, b) => a - b);
  const out: { text: string; marks: Mark[] }[] = [];
  for (let i = 0; i < points.length - 1; i++) {
    const [a, b] = [points[i], points[i + 1]];
    if (b > a) out.push({ text: text.slice(a, b), marks: marks.filter((m) => m.start <= a && m.end >= b) });
  }
  return out;
}

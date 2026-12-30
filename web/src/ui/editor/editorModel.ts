import { liveQuery, type Subscription } from 'dexie';
import { detectShortcut } from '../../core/blockShortcuts';
import { uuidv7 } from '../../core/ids';
import { saveDelay } from '../../core/saveDelay';
import { adjustMarks, hasMark, normalizeMarks, setMarkValue, shiftMarks, splitMarks, toggleMark } from '../../core/marks';
import type { ImportedFile } from '../../data/attachments';
import type { Draft } from '../../data/drafts';
import type { NotesRepo } from '../../data/notesRepo';
import type { BlockRecord, BlockType, Mark, MarkType, ValueMarkType } from '../../data/records';

export const LIST_TYPES: ReadonlySet<BlockType> = new Set(['bullet', 'numbered', 'checkbox']);
/** Bloki bez edytowalnego tekstu w tej wersji (kreska, obraz, plik). */
export const NON_TEXT_TYPES: ReadonlySet<BlockType> = new Set(['divider', 'image', 'file']);
const MAX_INDENT = 6;

/** Blok w edytorze (kopia robocza — zapisuje się do bazy w tle). */
export interface EditorBlock {
  id: string;
  type: BlockType;
  level: number | null;
  indent: number;
  checked: boolean;
  text: string;
  marks: Mark[];
  conflictOf: string | null;
  attachmentId: string | null;
  /** Grupa („blok” do przesuwania); null = zwykły ciągły tekst. */
  groupId: string | null;
}

/** Zaznaczenie w notatce: od (startId, start) do (endId, end), w kolejności tekstu. */
export interface DocRange {
  startId: string;
  start: number;
  endId: string;
  end: number;
}

/** Prośba o ustawienie kursora w bloku (token odróżnia kolejne prośby o to samo miejsce). */
export interface FocusRequest {
  id: string;
  start: number;
  end: number;
  /** Koniec zaznaczenia w innej linii (zaznaczenie przez kilka linii). */
  endId?: string;
  token: number;
}

let focusToken = 0;

/** Stan notatki do Cofnij/Ponów: kopie bloków w kolejności i blok z kursorem. */
interface Snapshot {
  blocks: EditorBlock[];
  focusId: string | null;
}

const HISTORY_LIMIT = 100;
/** Pisanie w tym samym bloku z przerwami krótszymi niż tyle ms to jeden krok cofania. */
const TYPING_GROUP_MS = 1200;

const copyBlock = (b: EditorBlock): EditorBlock => ({ ...b, marks: b.marks.map((m) => ({ ...m })) });
const sameContent = (a: EditorBlock, b: EditorBlock) =>
  a.type === b.type && a.level === b.level && a.indent === b.indent && a.checked === b.checked && a.text === b.text &&
  a.conflictOf === b.conflictOf && a.groupId === b.groupId && JSON.stringify(normalizeMarks(a.marks)) === JSON.stringify(normalizeMarks(b.marks));

/**
 * Edytor blokowy (odpowiednik EditorViewModel.kt). Interfejs zmienia się od razu, a zapisy do bazy idą
 * po kolei przez jedną kolejkę — pisanie nigdy nie czeka na bazę i nic nie ginie po zamknięciu notatki.
 */
export class EditorModel {
  blocks: EditorBlock[] = [];
  pinned = false;
  loaded = false;
  focus: FocusRequest | null = null;
  focusedId: string | null = null;
  /** Ctrl+B itp. bez zaznaczenia: formatowanie dla tekstu wpisanego zaraz w tym miejscu. */
  private pendingMarks: { id: string; at: number; types: Set<MarkType> } | null = null;

  private listeners = new Set<() => void>();
  private snapshot = 0;
  private ops: Promise<unknown> = Promise.resolve();
  /** Tekst czekający na zapis; `since` — od kiedy (saveDelay). */
  private textSaves = new Map<string, { timer: ReturnType<typeof setTimeout>; since: number }>();
  /** Bloki ze zmianami jeszcze niezapisanymi w bazie — zmiany z bazy ich nie nadpisują. */
  private pendingWrites = new Map<string, number>();
  private deleted = new Set<string>();
  private subscription: Subscription | undefined;
  private disposed = false;
  /** Historia Cofnij/Ponów: stany notatki (kopie bloków) sprzed zmian. */
  private undoStack: Snapshot[] = [];
  private redoStack: Snapshot[] = [];
  private lastTyping: { id: string; at: number } | null = null;
  /** Zmiana złożona z kilku kroków (np. usunięcie zaznaczenia i wklejenie) — jeden krok cofania. */
  private inBatch = false;
  /** Przeglądarka składa znak (IME) — nie rysujemy wtedy linii z kursorem od nowa. */
  composing = false;

  constructor(
    private readonly repo: NotesRepo,
    readonly noteId: string,
    private readonly isNew: boolean,
    /** Przygotowanie pliku (zmniejszenie zdjęcia, skrót, zapis lokalny) — patrz data/attachments.ts. */
    private readonly importFile: (file: File) => Promise<ImportedFile> = () => Promise.reject(new Error('brak')),
    /** Tylko czytanie (rola „viewer” albo notatka w koszu) — model niczego nie tworzy ani nie zapisuje. */
    readonly readOnly = false,
  ) {}

  // ------------------------------------------------------------------ cykl życia i React

  subscribe = (l: () => void) => {
    this.listeners.add(l);
    return () => this.listeners.delete(l);
  };

  getSnapshot = () => this.snapshot;

  private changed() {
    this.snapshot++;
    this.listeners.forEach((l) => l());
  }

  async load(): Promise<void> {
    const note = await this.repo.note(this.noteId);
    this.pinned = note?.pinned ?? false;
    if (this.disposed) return;
    this.blocks = (await this.repo.blocks(this.noteId)).map(toEditor);
    if (this.blocks.length === 0 && !this.readOnly) this.appendParagraph();
    this.loaded = true;
    if (this.isNew && !this.readOnly) {
      const last = this.blocks[this.blocks.length - 1];
      this.requestFocus(last.id, last.text.length);
    }
    this.changed();
    this.subscription = liveQuery(() => this.repo.blocks(this.noteId)).subscribe({
      next: (rows) => this.merge(rows),
      error: (e) => console.error(e),
    });
  }

  // ------------------------------------------------------------------ Cofnij / Ponów

  get canUndo() {
    return this.undoStack.length > 0;
  }

  get canRedo() {
    return this.redoStack.length > 0;
  }

  /**
   * Zapamiętuje stan przed zmianą. Pisanie w jednym bloku łączy się w jeden krok (do przerwy ~1 s),
   * każda zmiana struktury (Enter, typ, wcięcie, przeniesienie…) to osobny krok.
   */
  private checkpoint(kind: 'typing' | 'structure', id?: string) {
    if (this.readOnly || !this.loaded || this.inBatch) return;
    const now = Date.now();
    if (kind === 'typing') {
      if (this.lastTyping && this.lastTyping.id === id && now - this.lastTyping.at < TYPING_GROUP_MS) {
        this.lastTyping.at = now;
        return;
      }
      this.lastTyping = { id: id!, at: now };
    } else {
      this.lastTyping = null;
    }
    this.undoStack.push(this.takeSnapshot());
    if (this.undoStack.length > HISTORY_LIMIT) this.undoStack.shift();
    this.redoStack = [];
  }

  private takeSnapshot(): Snapshot {
    return { blocks: this.blocks.map(copyBlock), focusId: this.focusedId };
  }

  undo() {
    const target = this.undoStack.pop();
    if (!target) return;
    this.redoStack.push(this.takeSnapshot());
    this.restore(target);
  }

  redo() {
    const target = this.redoStack.pop();
    if (!target) return;
    this.undoStack.push(this.takeSnapshot());
    this.restore(target);
  }

  /**
   * Przywraca zapamiętany stan jako zwykłe zmiany (synchronizowane jak każde inne): usuwa bloki, których
   * w nim nie było, odtwarza brakujące (z nowym id — usuniętego rekordu nie da się wskrzesić), poprawia treść
   * i kolejność.
   */
  private restore(target: Snapshot) {
    this.flushAll();
    this.lastTyping = null;
    const targetIds = new Set(target.blocks.map((b) => b.id));
    for (const b of this.blocks) {
      if (targetIds.has(b.id)) continue;
      this.deleted.add(b.id);
      this.cancelTextSave(b.id);
      this.enqueue(b.id, () => this.repo.deleteBlock(this.noteId, b.id));
    }
    const current = new Map(this.blocks.map((b) => [b.id, b]));
    const renamed = new Map<string, string>();
    const next: EditorBlock[] = [];
    let prevId: string | null = null;
    // Kolejność bloków, które zostają — żeby przesuwać tylko te, które naprawdę zmieniły miejsce
    const kept = this.blocks.filter((b) => targetIds.has(b.id)).map((b) => b.id);
    const keptIndex = new Map(kept.map((id, i) => [id, i]));
    let lastKept = -1;
    for (const t of target.blocks) {
      const existing = current.get(t.id);
      if (!existing) {
        const copy = { ...copyBlock(t), id: uuidv7() };
        renamed.set(t.id, copy.id);
        const after = prevId;
        this.enqueue(copy.id, () => this.repo.insertBlockAfter(this.noteId, after, {
          id: copy.id, type: copy.type, text: copy.text, marks: normalizeMarks(copy.marks), level: copy.level,
          indent: copy.indent, attachmentId: copy.attachmentId, checked: copy.checked, groupId: copy.groupId,
        }));
        next.push(copy);
        prevId = copy.id;
        continue;
      }
      const index = keptIndex.get(t.id)!;
      if (index < lastKept) {
        const after = prevId;
        this.enqueue(t.id, () => this.repo.moveBlock(this.noteId, t.id, after));
      } else {
        lastKept = index;
      }
      if (!sameContent(existing, t)) {
        const patch = {
          type: t.type, level: t.level, indent: t.indent, checked: t.checked, text: t.text,
          marks: normalizeMarks(t.marks), conflictOf: t.conflictOf, groupId: t.groupId,
        };
        this.cancelTextSave(t.id);
        this.enqueue(t.id, () => this.repo.updateBlock(this.noteId, t.id, patch));
      }
      next.push(copyBlock(t));
      prevId = t.id;
    }
    // Odtworzone bloki mają nowe id — w pozostałej historii też
    if (renamed.size > 0) {
      for (const snap of [...this.undoStack, ...this.redoStack]) {
        snap.blocks = snap.blocks.map((b) => (renamed.has(b.id) ? { ...b, id: renamed.get(b.id)! } : b));
        if (snap.focusId && renamed.has(snap.focusId)) snap.focusId = renamed.get(snap.focusId)!;
      }
    }
    this.blocks = next.length > 0 ? next : this.blocks;
    if (next.length === 0) this.appendParagraph();
    const focus = (target.focusId && (renamed.get(target.focusId) ?? target.focusId)) || this.blocks[0]?.id;
    const fb = focus ? this.block(focus) : undefined;
    if (fb && !NON_TEXT_TYPES.has(fb.type)) this.requestFocus(fb.id, fb.text.length);
    else this.changed();
  }

  // ------------------------------------------------------------------ przenoszenie bloków

  /** Linie, które przesuwają się razem z `id`: cała jego grupa albo sama linia. */
  unitOf(id: string): string[] {
    const i = this.blocks.findIndex((b) => b.id === id);
    if (i < 0) return [];
    const g = this.blocks[i].groupId;
    if (!g) return [id];
    let a = i;
    let z = i;
    while (this.blocks[a - 1]?.groupId === g) a--;
    while (this.blocks[z + 1]?.groupId === g) z++;
    return this.blocks.slice(a, z + 1).map((b) => b.id);
  }

  /** Przeciągnięcie: linie `ids` (kolejne) trafiają za `afterId` (null = na początek). */
  moveUnit(ids: string[], afterId: string | null) {
    if (this.readOnly || ids.length === 0 || (afterId !== null && ids.includes(afterId))) return;
    const moving = this.blocks.filter((b) => ids.includes(b.id));
    const rest = this.blocks.filter((b) => !ids.includes(b.id));
    const to = afterId === null ? 0 : rest.findIndex((b) => b.id === afterId) + 1;
    if (afterId !== null && to === 0) return;
    const from = this.blocks.findIndex((b) => b.id === moving[0].id);
    if (to === from) return; // bez zmiany miejsca
    this.checkpoint('structure');
    moving.forEach((b) => this.flushText(b.id));
    rest.splice(to, 0, ...moving);
    this.blocks = rest;
    let after = afterId;
    for (const b of moving) {
      const a = after;
      this.enqueue(b.id, () => this.repo.moveBlock(this.noteId, b.id, a));
      after = b.id;
    }
    const f = moving.find((b) => b.id === this.focusedId);
    if (f && !NON_TEXT_TYPES.has(f.type)) this.requestFocus(f.id, f.text.length);
    else this.changed();
  }

  /** Jedna linia za `afterId` (zgodność ze starszym kodem i testami). */
  moveBlock(id: string, afterId: string | null) {
    this.moveUnit([id], afterId);
  }

  /** Alt+Shift+↑/↓: linia (albo cały blok, w którym jest) o jedno miejsce w górę / w dół. */
  moveBy(id: string, direction: -1 | 1) {
    const unit = this.unitOf(id);
    if (unit.length === 0) return;
    const first = this.blocks.findIndex((b) => b.id === unit[0]);
    const last = first + unit.length - 1;
    if (direction < 0 && first > 0) {
      const prev = this.unitOf(this.blocks[first - 1].id);
      const at = this.blocks.findIndex((b) => b.id === prev[0]);
      this.moveUnit(unit, this.blocks[at - 1]?.id ?? null);
    }
    if (direction > 0 && last < this.blocks.length - 1) {
      const next = this.unitOf(this.blocks[last + 1].id);
      this.moveUnit(unit, next[next.length - 1]);
    }
  }

  // ------------------------------------------------------------------ bloki (grupy linii)

  /**
   * Zaznaczone linie stają się blokiem do przesuwania. Gdy wszystkie są już w jednym bloku — blok się rozpada
   * z powrotem na zwykły tekst.
   */
  toggleGroup(r: DocRange) {
    const i = this.blocks.findIndex((b) => b.id === r.startId);
    const j = this.blocks.findIndex((b) => b.id === r.endId);
    if (this.readOnly || i < 0 || j < i) return;
    this.checkpoint('structure');
    const lines = this.blocks.slice(i, j + 1);
    const g = lines[0].groupId;
    if (g && lines.every((b) => b.groupId === g)) {
      for (const id of this.unitOf(lines[0].id)) this.setGroup(this.block(id)!, null);
    } else {
      const id = uuidv7();
      lines.forEach((b) => this.setGroup(b, id));
      this.fixSplitGroups();
    }
    this.requestFocus(r.startId, r.start, r.end, r.endId);
  }

  /** Czy linia jest w bloku (do stanu przycisku). */
  inGroup(id: string | null): boolean {
    return !!(id && this.block(id)?.groupId);
  }

  private setGroup(b: EditorBlock, groupId: string | null) {
    if (b.groupId === groupId) return;
    b.groupId = groupId;
    this.cancelTextSave(b.id);
    this.enqueue(b.id, () => this.repo.updateBlock(this.noteId, b.id, { groupId }));
  }

  /** Blok przecięty na dwie części (np. środek zaznaczony jako nowy blok) — druga część dostaje własne id. */
  private fixSplitGroups() {
    const seen = new Set<string>();
    let prev: string | null = null;
    let renamed: string | null = null;
    for (const b of this.blocks) {
      const g = b.groupId;
      if (g && g === prev) {
        if (renamed) this.setGroup(b, renamed);
        continue;
      }
      renamed = null;
      prev = g;
      if (!g) continue;
      if (seen.has(g)) {
        renamed = uuidv7();
        this.setGroup(b, renamed);
      }
      seen.add(g);
    }
  }

  // ------------------------------------------------------------------ zaznaczenie przez kilka linii

  /** Zwykły tekst zaznaczenia (do schowka): linie rozdzielone znakiem nowej linii. */
  textOf(r: DocRange): string {
    const i = this.blocks.findIndex((b) => b.id === r.startId);
    const j = this.blocks.findIndex((b) => b.id === r.endId);
    if (i < 0 || j < i) return '';
    return this.blocks.slice(i, j + 1)
      .filter((b) => !NON_TEXT_TYPES.has(b.type))
      .map((b) => {
        const from = b.id === r.startId ? r.start : 0;
        const to = b.id === r.endId ? r.end : b.text.length;
        return b.text.slice(from, to);
      })
      .join('\n');
  }

  /**
   * Usuwa zaznaczenie: początek pierwszej linii i koniec ostatniej zostają jedną linią, linie pomiędzy znikają.
   * Zdjęcia i pliki w zaznaczeniu znikają tylko z notatki (załącznik zostaje), więc Cofnij je przywraca.
   * Zwraca miejsce, w którym stoi teraz kursor.
   */
  deleteRange(r: DocRange): { id: string; at: number } | null {
    const i = this.blocks.findIndex((b) => b.id === r.startId);
    const j = this.blocks.findIndex((b) => b.id === r.endId);
    if (this.readOnly || i < 0 || j < i) return null;
    this.checkpoint('structure');
    const range = this.blocks.slice(i, j + 1);
    const textual = range.filter((b) => !NON_TEXT_TYPES.has(b.type));
    if (textual.length === 0) {
      range.forEach((b) => this.removeBlock(b.id));
      if (this.blocks.length === 0) this.appendParagraph();
      const near = this.blocks[Math.min(i, this.blocks.length - 1)];
      if (!NON_TEXT_TYPES.has(near.type)) this.requestFocus(near.id, 0);
      return null;
    }
    const first = textual[0];
    const last = textual[textual.length - 1];
    const start = first === range[0] ? r.start : 0;
    const end = last === range[range.length - 1] ? r.end : last.text.length;
    if (first === last) {
      const text = first.text.slice(0, start) + first.text.slice(end);
      first.marks = adjustMarks(first.text, text, first.marks);
      first.text = text;
    } else {
      const [head] = splitMarks(first.marks, start);
      const [, tail] = splitMarks(last.marks, end);
      first.text = first.text.slice(0, start) + last.text.slice(end);
      first.marks = normalizeMarks([...head, ...shiftMarks(tail, start)]);
    }
    this.saveText(first.id);
    for (const b of range) if (b !== first) this.removeBlock(b.id);
    this.requestFocus(first.id, start);
    return { id: first.id, at: start };
  }

  /** Wpisanie / wklejenie w miejsce zaznaczenia (także przez kilka linii) — jeden krok cofania. */
  replaceRange(r: DocRange, text: string) {
    if (r.startId === r.endId) {
      if (text === '\n' && this.block(r.startId)?.type !== 'code') this.split(r.startId, r.start, r.end);
      else this.paste(r.startId, r.start, r.end, text);
      return;
    }
    this.batch(() => {
      const at = this.deleteRange(r);
      if (!at || !text) return;
      if (text === '\n') this.split(at.id, at.at, at.at);
      else this.paste(at.id, at.at, at.at, text);
    });
  }

  /** Pogrubienie itp. dla zaznaczenia przez kilka linii: wszędzie jest — zdejmuje, inaczej — dodaje. */
  toggleMarkRange(r: DocRange, type: MarkType) {
    if (r.startId === r.endId) return this.toggleMark(r.startId, type, r.start, r.end);
    const parts = this.partsOf(r);
    if (parts.length === 0) return;
    const all = parts.every(({ b, from, to }) => to <= from || hasMark(b.marks, type, from, to));
    this.checkpoint('structure');
    for (const { b, from, to } of parts) {
      if (to <= from) continue;
      const cleared = setMarkValue(b.marks, type, from, to, null);
      b.marks = all ? cleared : normalizeMarks([...cleared, { type, start: from, end: to }]);
      this.saveText(b.id);
    }
    this.requestFocus(r.startId, r.start, r.end, r.endId);
  }

  /** Kolor / czcionka / rozmiar dla zaznaczenia (także przez kilka linii). */
  setStyleRange(r: DocRange, type: ValueMarkType, value: string | null) {
    const parts = this.partsOf(r);
    if (parts.length === 0) return;
    this.checkpoint('structure');
    for (const { b, from, to } of parts) {
      if (to <= from) continue;
      b.marks = setMarkValue(b.marks, type, from, to, value);
      this.saveText(b.id);
    }
    this.requestFocus(r.startId, r.start, r.end, r.endId);
  }

  /** Linie tekstu w zaznaczeniu z zakresem znaków w każdej z nich. */
  private partsOf(r: DocRange): { b: EditorBlock; from: number; to: number }[] {
    const i = this.blocks.findIndex((b) => b.id === r.startId);
    const j = this.blocks.findIndex((b) => b.id === r.endId);
    if (i < 0 || j < i) return [];
    return this.blocks.slice(i, j + 1)
      .filter((b) => !NON_TEXT_TYPES.has(b.type))
      .map((b) => ({ b, from: b.id === r.startId ? r.start : 0, to: b.id === r.endId ? r.end : b.text.length }));
  }

  private batch(fn: () => void) {
    this.checkpoint('structure');
    this.inBatch = true;
    try {
      fn();
    } finally {
      this.inBatch = false;
    }
  }

  // ------------------------------------------------------------------ linki

  /** Link na zakresie [start, end) albo jego usunięcie (`href` = null). */
  setLink(id: string, start: number, end: number, href: string | null) {
    const b = this.block(id);
    if (!b || end <= start) return;
    this.checkpoint('structure');
    const others: Mark[] = [];
    for (const m of b.marks) {
      if (m.type !== 'link' || m.end <= start || m.start >= end) {
        others.push(m);
        continue;
      }
      if (m.start < start) others.push({ ...m, end: start });
      if (m.end > end) others.push({ ...m, start: end });
    }
    b.marks = normalizeMarks(href ? [...others, { type: 'link', start, end, href }] : others);
    this.saveText(id);
    this.requestFocus(id, end);
  }

  /** Kolor, czcionka albo rozmiar zaznaczenia (`value` = null — domyślny). */
  setStyle(id: string, type: ValueMarkType, start: number, end: number, value: string | null) {
    const b = this.block(id);
    if (!b || end <= start) return;
    this.checkpoint('structure');
    b.marks = setMarkValue(b.marks, type, start, end, value);
    this.saveText(id);
    this.requestFocus(id, start, end);
  }

  /** Link pod kursorem (do edycji). */
  linkAt(id: string, pos: number): Mark | undefined {
    return this.block(id)?.marks.find((m) => m.type === 'link' && m.start <= pos && m.end >= pos);
  }

  // ------------------------------------------------------------------ zdjęcia i pliki

  /**
   * Dodaje pliki jako bloki za `afterId` (domyślnie za blokiem z kursorem). Zwraca komunikaty o plikach,
   * których nie udało się dodać (np. za duże).
   */
  async addFiles(files: File[], afterId: string | null = this.focusedId): Promise<string[]> {
    const errors: string[] = [];
    this.checkpoint('structure');
    let anchor = afterId && this.block(afterId) ? afterId : (this.blocks[this.blocks.length - 1]?.id ?? null);
    for (const file of files) {
      let imported: ImportedFile;
      try {
        imported = await this.importFile(file);
      } catch (e) {
        errors.push(e instanceof Error ? e.message : `Nie udało się dodać „${file.name}”`);
        continue;
      }
      if (this.disposed) break;
      const b: EditorBlock = {
        id: uuidv7(), type: imported.isImage ? 'image' : 'file', level: null, indent: 0, checked: false, text: '',
        marks: [], conflictOf: null, attachmentId: uuidv7(), groupId: null,
      };
      const index = anchor ? this.blocks.findIndex((x) => x.id === anchor) + 1 : 0;
      this.blocks.splice(index, 0, b);
      const after = anchor;
      this.enqueue(b.id, () => this.repo.addAttachment(this.noteId, after, imported, b.id, b.attachmentId!));
      anchor = b.id;
      this.changed();
    }
    // Za ostatnim zdjęciem zostawiamy pusty akapit, żeby od razu dało się pisać dalej
    const i = this.blocks.findIndex((x) => x.id === anchor);
    if (anchor && i >= 0 && !NON_TEXT_TYPES.has(this.blocks[i].type)) return errors;
    const next = this.blocks[i + 1];
    if (next && !NON_TEXT_TYPES.has(next.type)) {
      this.requestFocus(next.id, 0);
    } else if (anchor) {
      const p: EditorBlock = {
        id: uuidv7(), type: 'paragraph', level: null, indent: 0, checked: false, text: '', marks: [], conflictOf: null,
        attachmentId: null, groupId: null,
      };
      this.blocks.splice(i + 1, 0, p);
      this.enqueueCreate(anchor, p);
      this.requestFocus(p.id, 0);
    }
    return errors;
  }

  /** Usuwa blok zdjęcia/pliku razem z załącznikiem. */
  removeAttachment(id: string) {
    // Rekord załącznika znika na serwerze — tego bloku nie da się przywrócić, więc nie ma go też w historii
    for (const snap of [...this.undoStack, ...this.redoStack]) snap.blocks = snap.blocks.filter((b) => b.id !== id);
    this.blocks = this.blocks.filter((x) => x.id !== id);
    this.deleted.add(id);
    this.enqueue(id, () => this.repo.deleteAttachmentBlock(this.noteId, id));
    if (this.blocks.length === 0) this.appendParagraph();
    this.changed();
  }

  /** Zamknięcie notatki: zapis zaległego tekstu; pusta nowa notatka znika. */
  dispose(): Promise<unknown> {
    this.disposed = true;
    this.subscription?.unsubscribe();
    this.flushAll();
    if (this.isNew) this.enqueue('', () => this.repo.discardIfEmpty(this.noteId));
    return this.ops;
  }

  // ------------------------------------------------------------------ pisanie

  block(id: string): EditorBlock | undefined {
    return this.blocks.find((b) => b.id === id);
  }

  /**
   * Nowy tekst bloku z klawiatury. Zwraca położenie kursora, jeśli edytor zmienił tekst
   * (skrót Markdown), albo null, gdy tekst został przyjęty bez zmian.
   */
  input(id: string, text: string, caret: number): number | null {
    const b = this.block(id);
    if (!b || text === b.text) return null;
    this.checkpoint('typing', id);
    let marks = adjustMarks(b.text, text, b.marks);
    marks = this.applyPendingMarks(b, text, marks);

    // Przeglądarka wstawiła nową linię (np. Enter z klawiatury ekranowej, którego nie przechwyciliśmy)
    const nl = text.indexOf('\n');
    if (nl >= 0 && b.type !== 'code') {
      b.text = text;
      b.marks = marks;
      this.split(id, nl, nl + 1);
      return null;
    }

    if (b.type === 'paragraph') {
      const m = detectShortcut(text);
      if (m) {
        const removed = text.length - m.text.length;
        b.text = m.text;
        b.marks = shiftMarks(marks, -removed).filter((x) => x.start >= 0 && x.end > x.start);
        this.changeType(b, m.type, m.level);
        const pos = Math.max(0, caret - removed);
        this.requestFocus(b.id, pos);
        return pos;
      }
    }

    b.text = text;
    b.marks = marks;
    this.scheduleTextSave(id);
    this.changed();
    return null;
  }

  /** Enter: dzieli blok w miejscu zaznaczenia [start, end). */
  split(id: string, start: number, end: number) {
    const i = this.blocks.findIndex((x) => x.id === id);
    if (i < 0) return;
    const b = this.blocks[i];
    const listLike = LIST_TYPES.has(b.type);
    if (!this.lastTyping || this.lastTyping.id !== id) this.checkpoint('structure');
    else this.lastTyping = null; // Enter zaraz po pisaniu cofa się razem z wpisanym tekstem
    const g = b.groupId;
    if (g && b.text.length === 0 && !listLike && this.blocks[i + 1]?.groupId !== g && this.blocks[i - 1]?.groupId === g) {
      // Enter w pustej ostatniej linii bloku wychodzi z bloku (jak z listy)
      this.setGroup(b, null);
      this.changed();
      this.requestFocus(b.id, 0);
      return;
    }
    if (listLike && b.text.length === 0) {
      // Enter w pustym punkcie listy kończy listę
      this.changeType(b, 'paragraph', null);
      this.requestFocus(b.id, 0);
      return;
    }
    const text = b.text.slice(0, start) + b.text.slice(end);
    const marks = adjustMarks(b.text, text, b.marks);
    const [beforeMarks, afterMarks] = splitMarks(marks, start);
    const after = text.slice(start);
    b.text = text.slice(0, start);
    b.marks = beforeMarks;
    this.saveText(b.id);
    // Wklejone wiele linii = wiele bloków
    const lines = after.split('\n');
    const type: BlockType = listLike ? b.type : 'paragraph';
    let anchor = b;
    let index = i;
    lines.forEach((line, n) => {
      const created: EditorBlock = {
        id: uuidv7(), type, level: null, indent: listLike ? b.indent : 0, checked: false, text: line,
        marks: n === 0 && lines.length === 1 ? afterMarks : [], conflictOf: null, attachmentId: null, groupId: b.groupId,
      };
      this.blocks.splice(++index, 0, created);
      this.enqueueCreate(anchor.id, created);
      anchor = created;
    });
    this.requestFocus(anchor.id, lines.length === 1 ? 0 : anchor.text.length);
  }

  /** Wklejenie zwykłego tekstu w miejsce zaznaczenia; wiele linii = wiele bloków. */
  paste(id: string, start: number, end: number, pasted: string) {
    const b = this.block(id);
    if (!b) return;
    this.checkpoint('structure');
    const clean = pasted.replace(/\r\n?/g, '\n');
    const text = b.text.slice(0, start) + clean + b.text.slice(end);
    const marks = adjustMarks(b.text, text, b.marks);
    const nl = clean.indexOf('\n');
    if (nl < 0 || b.type === 'code') {
      b.text = text;
      b.marks = marks;
      this.saveText(id);
      this.requestFocus(id, start + clean.length);
      return;
    }
    // Pierwsza linia zostaje w bloku, reszta — nowe bloki; kursor na końcu wklejonego tekstu
    const tail = b.text.slice(end);
    b.text = text;
    b.marks = marks;
    this.split(id, start + nl, start + nl + 1);
    const last = this.blocks.findIndex((x) => x.id === this.focus?.id);
    if (last >= 0) this.requestFocus(this.blocks[last].id, this.blocks[last].text.length - tail.length);
  }

  /** Backspace na początku: najpierw zamienia blok w zwykły akapit, potem łączy z poprzednim. */
  backspaceAtStart(id: string) {
    const i = this.blocks.findIndex((x) => x.id === id);
    if (i < 0) return;
    this.checkpoint('structure');
    const b = this.blocks[i];
    if (b.type !== 'paragraph') {
      if (b.indent > 0 && LIST_TYPES.has(b.type)) return this.setIndent(id, b.indent - 1);
      this.changeType(b, 'paragraph', null);
      this.requestFocus(b.id, 0);
      return;
    }
    if (i === 0) return;
    const prev = this.blocks[i - 1];
    if (prev.type === 'divider') {
      this.removeBlock(prev.id);
      this.requestFocus(b.id, 0);
      return;
    }
    if (NON_TEXT_TYPES.has(prev.type)) return;
    this.joinInto(prev, b);
  }

  /** Delete na końcu: dołącza następny blok do tego. */
  deleteAtEnd(id: string) {
    const i = this.blocks.findIndex((x) => x.id === id);
    const next = this.blocks[i + 1];
    if (i < 0 || !next) return;
    this.checkpoint('structure');
    if (next.type === 'divider') return this.removeBlock(next.id);
    if (NON_TEXT_TYPES.has(next.type)) return;
    this.joinInto(this.blocks[i], next);
  }

  private joinInto(target: EditorBlock, source: EditorBlock) {
    const joinAt = target.text.length;
    target.text += source.text;
    target.marks = normalizeMarks([...target.marks, ...shiftMarks(source.marks, joinAt)]);
    this.saveText(target.id);
    this.removeBlock(source.id);
    this.requestFocus(target.id, joinAt);
  }

  /** Ctrl+B / Ctrl+I / Ctrl+U: formatowanie zaznaczenia (bez zaznaczenia — dla tekstu wpisanego zaraz potem). */
  toggleMark(id: string, type: MarkType, start: number, end: number) {
    const b = this.block(id);
    if (!b) return;
    if (start === end) {
      const p = this.pendingMarks?.id === id && this.pendingMarks.at === start ? this.pendingMarks : null;
      const types = new Set(p?.types ?? []);
      if (types.has(type)) types.delete(type);
      else types.add(type);
      this.pendingMarks = { id, at: start, types };
      return;
    }
    this.checkpoint('structure');
    b.marks = toggleMark(b.marks, type, start, end);
    this.saveText(id);
    this.requestFocus(id, start, end);
  }

  /** Kursor przesunął się gdzie indziej — oczekujące formatowanie przestaje obowiązywać. */
  selectionMoved(id: string, at: number) {
    if (this.pendingMarks && (this.pendingMarks.id !== id || this.pendingMarks.at !== at)) this.pendingMarks = null;
  }

  private applyPendingMarks(b: EditorBlock, text: string, marks: Mark[]): Mark[] {
    const p = this.pendingMarks;
    if (!p || p.id !== b.id || p.types.size === 0) return marks;
    const inserted = text.length - b.text.length;
    const isInsertAt = inserted > 0 && text.slice(0, p.at) === b.text.slice(0, p.at) &&
      text.slice(p.at + inserted) === b.text.slice(p.at);
    if (!isInsertAt) {
      this.pendingMarks = null;
      return marks;
    }
    const added = [...p.types].map((type) => ({ type, start: p.at, end: p.at + inserted }));
    p.at += inserted;
    return normalizeMarks([...marks, ...added]);
  }

  // ------------------------------------------------------------------ pasek narzędzi, lista, menu

  /** Przełącza typ bloku z kursorem (drugie kliknięcie wraca do akapitu). */
  toggleType(type: BlockType, level: number | null = null) {
    const b = this.block(this.focusedId ?? '') ?? this.blocks.findLast((x) => !NON_TEXT_TYPES.has(x.type));
    if (!b) return;
    this.checkpoint('structure');
    if (b.type === type && (type !== 'heading' || b.level === level)) this.changeType(b, 'paragraph', null);
    else this.changeType(b, type, type === 'heading' ? (level ?? 1) : null);
    this.requestFocus(b.id, b.text.length);
  }

  toggleChecked(id: string) {
    const b = this.block(id);
    if (!b) return;
    this.checkpoint('structure');
    b.checked = !b.checked;
    this.saveStructure(b);
    this.changed();
  }

  /** Tab / Shift+Tab na liście. */
  setIndent(id: string, indent: number) {
    const b = this.block(id);
    if (!b || !LIST_TYPES.has(b.type)) return;
    const value = Math.max(0, Math.min(MAX_INDENT, indent));
    if (value === b.indent) return;
    this.checkpoint('structure');
    b.indent = value;
    this.saveStructure(b);
    this.changed();
  }

  /** Kopia konfliktowa przejrzana — zostaje zwykłym blokiem. */
  resolveConflict(id: string) {
    const b = this.block(id);
    if (!b) return;
    this.checkpoint('structure');
    b.conflictOf = null;
    this.enqueue(id, () => this.repo.updateBlock(this.noteId, id, { conflictOf: null }));
    this.changed();
  }

  /** Kliknięcie pustego miejsca pod notatką: kursor na końcu (albo nowy akapit za listą/nagłówkiem). */
  focusEnd() {
    if (this.readOnly) return;
    const last = this.blocks[this.blocks.length - 1];
    if (!last || last.type !== 'paragraph') {
      const b = this.appendParagraph();
      this.requestFocus(b.id, 0);
    } else {
      this.requestFocus(last.id, last.text.length);
    }
  }

  /** Enter w polu tytułu: kursor na początek pierwszego bloku tekstu. */
  focusStart() {
    const first = this.blocks.find((b) => !NON_TEXT_TYPES.has(b.type));
    if (first) this.requestFocus(first.id, 0);
    else if (!this.readOnly) this.requestFocus(this.appendParagraph().id, 0);
  }

  togglePin() {
    this.pinned = !this.pinned;
    const value = this.pinned;
    this.enqueue('', () => this.repo.setPinned(this.noteId, value));
    this.changed();
  }

  moveToTrash(): Promise<unknown> {
    this.flushAll();
    return this.enqueue('', () => this.repo.moveToTrash(this.noteId));
  }

  onFocus(id: string) {
    this.focusedId = id;
    this.changed(); // pasek narzędzi pokazuje stan bloku z kursorem
  }

  /** Kursor przeszedł do linii `id` (pozycja `at`) — zapis poprzedniej linii, stan paska narzędzi. */
  caretIn(id: string, at: number) {
    this.selectionMoved(id, at);
    if (this.focusedId === id) return;
    const prev = this.focusedId;
    this.focusedId = id;
    if (prev) this.flushText(prev);
    this.changed();
  }

  /** Ustawienie kursora z zewnątrz (np. po odtworzeniu widoku). */
  focusAt(id: string, start: number, end: number = start) {
    this.requestFocus(id, start, end);
  }

  onBlur(id: string) {
    if (this.focusedId === id) this.focusedId = null;
    this.flushText(id);
  }

  consumeFocus(request: FocusRequest) {
    if (this.focus === request) this.focus = null;
  }

  // ------------------------------------------------------------------ zapisy

  private changeType(b: EditorBlock, type: BlockType, level: number | null) {
    b.type = type;
    b.level = level;
    if (type === 'paragraph' || !LIST_TYPES.has(type)) b.indent = 0;
    if (type !== 'checkbox') b.checked = false;
    this.saveStructure(b);
    this.changed();
  }

  private removeBlock(id: string) {
    this.blocks = this.blocks.filter((x) => x.id !== id);
    this.cancelTextSave(id);
    this.deleted.add(id);
    this.enqueue(id, () => this.repo.deleteBlock(this.noteId, id));
    this.changed();
  }

  private scheduleTextSave(id: string) {
    const now = Date.now();
    const since = this.textSaves.get(id)?.since ?? now;
    this.cancelTextSave(id);
    const timer = setTimeout(() => {
      this.textSaves.delete(id);
      this.saveText(id);
    }, saveDelay(400, since, now));
    this.textSaves.set(id, { timer, since });
  }

  private cancelTextSave(id: string): boolean {
    const waiting = this.textSaves.get(id);
    if (!waiting) return false;
    clearTimeout(waiting.timer);
    this.textSaves.delete(id);
    return true;
  }

  private flushText(id: string) {
    if (this.cancelTextSave(id)) this.saveText(id);
  }

  private flushAll() {
    [...this.textSaves.keys()].forEach((id) => this.flushText(id));
  }

  /** Tekst, którego może jeszcze nie być w bazie (patrz data/drafts.ts). */
  drafts(): Draft[] {
    return this.blocks
      .filter((b) => this.textSaves.has(b.id) || this.pendingWrites.has(b.id))
      .map((b) => ({ noteId: this.noteId, blockId: b.id, text: b.text, marks: normalizeMarks(b.marks) }));
  }

  /** Zapis zaległego tekstu od razu; kończy się, gdy jest w bazie. */
  save(): Promise<unknown> {
    this.flushAll();
    return this.ops;
  }

  private saveText(id: string) {
    const b = this.block(id);
    if (!b) return;
    const text = b.text;
    const marks = normalizeMarks(b.marks);
    this.enqueue(id, () => this.repo.updateText(this.noteId, id, text, marks));
  }

  private saveStructure(b: EditorBlock) {
    this.cancelTextSave(b.id);
    const patch = {
      type: b.type, level: b.level, indent: b.indent, checked: b.checked, text: b.text, marks: normalizeMarks(b.marks),
      groupId: b.groupId,
    };
    this.enqueue(b.id, () => this.repo.updateBlock(this.noteId, b.id, patch));
  }

  private enqueueCreate(afterId: string | null, b: EditorBlock) {
    const fields = {
      id: b.id, type: b.type, text: b.text, marks: normalizeMarks(b.marks), level: b.level, indent: b.indent,
      groupId: b.groupId,
    };
    this.enqueue(b.id, () => this.repo.insertBlockAfter(this.noteId, afterId, fields));
  }

  private appendParagraph(): EditorBlock {
    const b: EditorBlock = {
      id: uuidv7(), type: 'paragraph', level: null, indent: 0, checked: false, text: '', marks: [], conflictOf: null,
      attachmentId: null, groupId: null,
    };
    const after = this.blocks[this.blocks.length - 1]?.id ?? null;
    this.blocks.push(b);
    this.enqueueCreate(after, b);
    return b;
  }

  private enqueue(id: string, op: () => Promise<unknown>): Promise<unknown> {
    this.pendingWrites.set(id, (this.pendingWrites.get(id) ?? 0) + 1);
    this.ops = this.ops
      .then(op)
      .catch((e) => console.error('Zapis nieudany', e))
      .finally(() => {
        const left = (this.pendingWrites.get(id) ?? 1) - 1;
        if (left <= 0) this.pendingWrites.delete(id);
        else this.pendingWrites.set(id, left);
      });
    return this.ops;
  }

  private requestFocus(id: string, start: number, end: number = start, endId?: string) {
    this.focus = { id, start, end, endId: endId && endId !== id ? endId : undefined, token: ++focusToken };
    this.changed();
  }

  // ------------------------------------------------------------------ zmiany z innych urządzeń

  private isBusy(id: string) {
    return id === this.focusedId || this.textSaves.has(id) || (this.pendingWrites.get(id) ?? 0) > 0;
  }

  /** Nakłada zmiany z bazy (np. z synchronizacji) na bloki, których użytkownik akurat nie edytuje. */
  private merge(rows: BlockRecord[]) {
    if (this.disposed) return;
    const ids = new Set(rows.map((r) => r.id));
    let dirty = false;
    const kept = this.blocks.filter((b) => ids.has(b.id) || this.isBusy(b.id));
    if (kept.length !== this.blocks.length) dirty = true;
    this.blocks = kept;
    for (const id of this.deleted) if (!ids.has(id)) this.deleted.delete(id);
    let previous = -1;
    for (const rec of rows) {
      if (this.deleted.has(rec.id)) continue;
      const i = this.blocks.findIndex((b) => b.id === rec.id);
      if (i >= 0) {
        if (!this.isBusy(rec.id) && applyRecord(this.blocks[i], rec)) dirty = true;
        previous = i;
      } else {
        previous = Math.min(previous + 1, this.blocks.length);
        this.blocks.splice(previous, 0, toEditor(rec));
        dirty = true;
      }
    }
    if (this.blocks.length === 0 && this.loaded && !this.readOnly) {
      this.appendParagraph();
      dirty = true;
    }
    if (dirty) {
      this.blocks = [...this.blocks];
      this.changed();
    }
  }
}

function toEditor(r: BlockRecord): EditorBlock {
  return {
    id: r.id, type: r.type, level: r.level, indent: r.indent, checked: r.checked, text: r.text,
    marks: r.marks ?? [], conflictOf: r.conflictOf, attachmentId: r.attachmentId, groupId: r.groupId ?? null,
  };
}

/** Nakłada stan z bazy na blok; zwraca true, gdy coś się zmieniło. */
function applyRecord(b: EditorBlock, r: BlockRecord): boolean {
  const next = toEditor(r);
  if (JSON.stringify(next) === JSON.stringify(b)) return false;
  Object.assign(b, next);
  return true;
}

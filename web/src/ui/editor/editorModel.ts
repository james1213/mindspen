import { liveQuery, type Subscription } from 'dexie';
import { detectShortcut } from '../../core/blockShortcuts';
import { uuidv7 } from '../../core/ids';
import { adjustMarks, normalizeMarks, shiftMarks, splitMarks, toggleMark } from '../../core/marks';
import type { ImportedFile } from '../../data/attachments';
import type { NotesRepo } from '../../data/notesRepo';
import type { BlockRecord, BlockType, Mark, MarkType } from '../../data/records';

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
}

/** Prośba o ustawienie kursora w bloku (token odróżnia kolejne prośby o to samo miejsce). */
export interface FocusRequest {
  id: string;
  start: number;
  end: number;
  token: number;
}

let focusToken = 0;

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
  private textSaves = new Map<string, ReturnType<typeof setTimeout>>();
  /** Bloki ze zmianami jeszcze niezapisanymi w bazie — zmiany z bazy ich nie nadpisują. */
  private pendingWrites = new Map<string, number>();
  private deleted = new Set<string>();
  private subscription: Subscription | undefined;
  private disposed = false;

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

  // ------------------------------------------------------------------ zdjęcia i pliki

  /**
   * Dodaje pliki jako bloki za `afterId` (domyślnie za blokiem z kursorem). Zwraca komunikaty o plikach,
   * których nie udało się dodać (np. za duże).
   */
  async addFiles(files: File[], afterId: string | null = this.focusedId): Promise<string[]> {
    const errors: string[] = [];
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
        marks: [], conflictOf: null, attachmentId: uuidv7(),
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
        attachmentId: null,
      };
      this.blocks.splice(i + 1, 0, p);
      this.enqueueCreate(anchor, p);
      this.requestFocus(p.id, 0);
    }
    return errors;
  }

  /** Usuwa blok zdjęcia/pliku razem z załącznikiem. */
  removeAttachment(id: string) {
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
        marks: n === 0 && lines.length === 1 ? afterMarks : [], conflictOf: null, attachmentId: null,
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
    if (b.type === type && (type !== 'heading' || b.level === level)) this.changeType(b, 'paragraph', null);
    else this.changeType(b, type, type === 'heading' ? (level ?? 1) : null);
    this.requestFocus(b.id, b.text.length);
  }

  toggleChecked(id: string) {
    const b = this.block(id);
    if (!b) return;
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
    b.indent = value;
    this.saveStructure(b);
    this.changed();
  }

  /** Kopia konfliktowa przejrzana — zostaje zwykłym blokiem. */
  resolveConflict(id: string) {
    const b = this.block(id);
    if (!b) return;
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

  /** Strzałka w górę / w dół na pierwszej / ostatniej linii bloku. */
  focusSibling(id: string, direction: -1 | 1): boolean {
    let i = this.blocks.findIndex((x) => x.id === id) + direction;
    while (this.blocks[i] && NON_TEXT_TYPES.has(this.blocks[i].type)) i += direction;
    const target = this.blocks[i];
    if (!target) return false;
    this.requestFocus(target.id, direction < 0 ? target.text.length : 0);
    return true;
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
    this.cancelTextSave(id);
    this.textSaves.set(
      id,
      setTimeout(() => {
        this.textSaves.delete(id);
        this.saveText(id);
      }, 400),
    );
  }

  private cancelTextSave(id: string): boolean {
    const t = this.textSaves.get(id);
    if (t === undefined) return false;
    clearTimeout(t);
    this.textSaves.delete(id);
    return true;
  }

  private flushText(id: string) {
    if (this.cancelTextSave(id)) this.saveText(id);
  }

  private flushAll() {
    [...this.textSaves.keys()].forEach((id) => this.flushText(id));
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
    };
    this.enqueue(b.id, () => this.repo.updateBlock(this.noteId, b.id, patch));
  }

  private enqueueCreate(afterId: string | null, b: EditorBlock) {
    const fields = {
      id: b.id, type: b.type, text: b.text, marks: normalizeMarks(b.marks), level: b.level, indent: b.indent,
    };
    this.enqueue(b.id, () => this.repo.insertBlockAfter(this.noteId, afterId, fields));
  }

  private appendParagraph(): EditorBlock {
    const b: EditorBlock = {
      id: uuidv7(), type: 'paragraph', level: null, indent: 0, checked: false, text: '', marks: [], conflictOf: null,
      attachmentId: null,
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

  private requestFocus(id: string, start: number, end: number = start) {
    this.focus = { id, start, end, token: ++focusToken };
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
    marks: r.marks ?? [], conflictOf: r.conflictOf, attachmentId: r.attachmentId,
  };
}

/** Nakłada stan z bazy na blok; zwraca true, gdy coś się zmieniło. */
function applyRecord(b: EditorBlock, r: BlockRecord): boolean {
  const next = toEditor(r);
  if (JSON.stringify(next) === JSON.stringify(b)) return false;
  Object.assign(b, next);
  return true;
}

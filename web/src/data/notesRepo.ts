import { detectShortcut } from '../core/blockShortcuts';
import { keyBetween } from '../core/fractionalIndex';
import { uuidv7 } from '../core/ids';
import { words } from '../core/textFold';
import type { LocalStore } from './localStore';
import type { ImportedFile } from './attachments';
import type { AttachmentRecord, BlockRecord, BlockType, Mark, NoteRecord, Patch } from './records';

export interface NoteListItem {
  note: NoteRecord;
  title: string;
  preview: string;
}

const byPosition = (a: BlockRecord, b: BlockRecord) =>
  a.position < b.position ? -1 : a.position > b.position ? 1 : a.id < b.id ? -1 : a.id > b.id ? 1 : 0;

/** Kolejność notatek: przypięte, potem od ostatnio edytowanych (api/README.md, rozdział 3). */
const byListOrder = (a: NoteRecord, b: NoteRecord) =>
  Number(b.pinned) - Number(a.pinned) || (a.editedAt < b.editedAt ? 1 : a.editedAt > b.editedAt ? -1 : 0);

/** Operacje na notatkach dla interfejsu. Każda zmiana zapisuje się lokalnie i trafia do outboxa (NotesRepository.kt). */
export class NotesRepo {
  constructor(
    private readonly store: LocalStore,
    private readonly inboxNotebookId: () => string | undefined,
    private readonly onChange: () => void,
  ) {}

  private get db() {
    return this.store.db;
  }

  // ------------------------------------------------------------------ odczyt

  async blocks(noteId: string): Promise<BlockRecord[]> {
    const all = await this.db.blocks.where('[noteId+position]').between([noteId, ''], [noteId, '￿']).toArray();
    return all.filter((b) => !b.deleted).sort(byPosition);
  }

  async note(noteId: string): Promise<NoteRecord | undefined> {
    const n = await this.db.notes.get(noteId);
    return n && !n.deleted ? n : undefined;
  }

  /** Lista notatek (bez kosza) z tytułem i podglądem; `query` — wyszukiwanie po prefiksach słów, bez polskich znaków. */
  async list(query: string): Promise<NoteListItem[]> {
    let notes: NoteRecord[];
    const q = words(query);
    if (q.length === 0) {
      notes = await this.db.notes.filter((n) => !n.deleted && n.trashedAt === null).toArray();
    } else {
      let ids: Set<string> | undefined;
      for (const w of q) {
        const hits = new Set(
          (await this.db.search.where('words').startsWith(w).toArray()).map((s) => s.noteId),
        );
        ids = ids ? new Set([...ids].filter((id) => hits.has(id))) : hits;
        if (ids.size === 0) break;
      }
      notes = (await this.db.notes.bulkGet([...(ids ?? [])])).filter(
        (n): n is NoteRecord => !!n && !n.deleted && n.trashedAt === null,
      );
    }
    notes.sort(byListOrder);
    return Promise.all(
      notes.map(async (note) => {
        const blocks = await this.blocks(note.id);
        const lines = blocks.map((b) => b.text.trim()).filter((t) => t.length > 0);
        if (lines.length === 0) {
          // Notatka z samym zdjęciem/plikiem — tytuł zamiast „Bez tytułu”
          const images = blocks.filter((b) => b.type === 'image').length;
          const files = blocks.filter((b) => b.type === 'file').length;
          if (images > 0) lines.push(images === 1 ? 'Zdjęcie' : `Zdjęcia (${images})`);
          else if (files > 0) lines.push(files === 1 ? 'Plik' : `Pliki (${files})`);
        }
        return { note, title: lines[0] ?? '', preview: lines.slice(1, 3).join(' · ') };
      }),
    );
  }

  // ------------------------------------------------------------------ zmiany

  /** Nowa notatka w Skrzynce; każda linia tekstu to osobny blok (skróty Markdown działają). */
  async createNote(text = '', id: string = uuidv7()): Promise<string> {
    const notebookId = this.inboxNotebookId();
    if (!notebookId) throw new Error('Brak zalogowanego użytkownika');
    await this.store.tx(async () => {
      await this.store.create('note', { id, notebookId, editedAt: this.store.now() });
      let position: string | null = null;
      const lines = text.replace(/\r\n?/g, '\n').trimEnd().split('\n');
      for (const line of lines) {
        position = keyBetween(position, null);
        const m = detectShortcut(line);
        await this.store.create('block', {
          id: uuidv7(), noteId: id, position, type: m?.type ?? 'paragraph', level: m?.level ?? null,
          text: m?.text ?? line, marks: [],
        });
      }
    });
    this.onChange();
    return id;
  }

  async updateBlock(noteId: string, blockId: string, patch: Patch): Promise<void> {
    await this.store.tx(async () => {
      await this.store.update('block', blockId, patch);
      await this.touch(noteId);
    });
    this.onChange();
  }

  updateText(noteId: string, blockId: string, text: string, marks: Mark[]): Promise<void> {
    return this.updateBlock(noteId, blockId, { text, marks });
  }

  /** Wstawia blok za `afterBlockId` (null = na początku notatki). */
  async insertBlockAfter(
    noteId: string,
    afterBlockId: string | null,
    fields: {
      id: string; type: BlockType; text: string; marks: Mark[]; level: number | null; indent: number;
      attachmentId?: string | null;
    },
  ): Promise<void> {
    await this.store.tx(async () => {
      const blocks = await this.blocks(noteId);
      const index = blocks.findIndex((b) => b.id === afterBlockId);
      const before = index >= 0 ? blocks[index].position : null;
      const after = blocks[index + 1]?.position ?? null;
      // Remis pozycji (np. dwa urządzenia offline) — wstawiamy za poprzednim
      const position = before !== null && after !== null && before >= after
        ? keyBetween(before, null)
        : keyBetween(before, after);
      await this.store.create('block', { ...fields, noteId, position });
      await this.touch(noteId);
    });
    this.onChange();
  }

  /** Nowy załącznik (zdjęcie albo plik) jako blok za `afterBlockId`. Plik musi być już zaimportowany (importFile). */
  async addAttachment(
    noteId: string, afterBlockId: string | null, file: ImportedFile, blockId: string = uuidv7(),
    attachmentId: string = uuidv7(),
  ) {
    await this.store.tx(async () => {
      await this.store.create('attachment', {
        id: attachmentId, noteId, sha256: file.sha256, mimeType: file.mimeType, fileName: file.fileName,
        size: file.size, width: file.width, height: file.height, thumbnailSha256: file.thumbnailSha256,
      });
      await this.insertBlockAfter(noteId, afterBlockId, {
        id: blockId, type: file.isImage ? 'image' : 'file', text: '', marks: [], level: null, indent: 0, attachmentId,
      });
    });
    this.onChange();
  }

  /** Usuwa blok zdjęcia/pliku razem z rekordem załącznika (bajty serwer usunie sam, gdy nikt ich nie używa). */
  async deleteAttachmentBlock(noteId: string, blockId: string): Promise<void> {
    await this.store.tx(async () => {
      const block = await this.db.blocks.get(blockId);
      await this.updateBlock(noteId, blockId, { deleted: true });
      if (block?.attachmentId) await this.store.update('attachment', block.attachmentId, { deleted: true });
    });
    this.onChange();
  }

  async attachment(id: string): Promise<AttachmentRecord | undefined> {
    const a = await this.db.attachments.get(id);
    return a && !a.deleted ? a : undefined;
  }

  async deleteBlock(noteId: string, blockId: string): Promise<void> {
    await this.updateBlock(noteId, blockId, { deleted: true });
  }

  async setPinned(noteId: string, pinned: boolean): Promise<void> {
    await this.store.update('note', noteId, { pinned });
    this.onChange();
  }

  async moveToTrash(noteId: string): Promise<void> {
    await this.store.update('note', noteId, { trashedAt: this.store.now() });
    this.onChange();
  }

  async restoreFromTrash(noteId: string): Promise<void> {
    await this.store.update('note', noteId, { trashedAt: null });
    this.onChange();
  }

  /**
   * Pusta notatka utworzona przed chwilą (ktoś kliknął „Nowa notatka” i się rozmyślił) znika:
   * niewysłana — bez śladu, już wysłana — do kosza (trwale usunąć można tylko notatkę z kosza).
   */
  async discardIfEmpty(noteId: string): Promise<boolean> {
    const note = await this.db.notes.get(noteId);
    if (!note || note.deleted || note.trashedAt !== null) return false;
    if ((await this.blocks(noteId)).some((b) => b.text.trim().length > 0 || ['divider', 'image', 'file'].includes(b.type))) return false;
    if (note.version === 0) await this.store.deleteNoteLocally(noteId);
    else await this.moveToTrash(noteId);
    return true;
  }

  private async touch(noteId: string) {
    await this.store.update('note', noteId, { editedAt: this.store.now() });
  }
}

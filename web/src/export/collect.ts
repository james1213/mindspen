import type { AppDb } from '../data/db';
import type { NotebookItem, NotesRepo } from '../data/notesRepo';
import type { AttachmentRecord, BlockRecord, NoteRecord } from '../data/records';

/* Wspólna część eksportu (.mindspen i .enex): które notatki, ich linie, tagi i bajty załączników. */

export interface ExportDeps {
  repo: NotesRepo;
  db: AppDb;
  /** Pobiera z serwera plik, którego nie ma na urządzeniu. */
  download: (sha256: string) => Promise<Blob>;
  version: string;
}

export interface ExportProgress {
  name: string;
  done: number;
  total: number;
}

export interface ExportedFile {
  fileName: string;
  notes: number;
  data: Blob;
}

export interface ExportResult {
  /** Gotowe pliki do zapisania na dysku. */
  files: ExportedFile[];
  notes: number;
  attachments: number;
  /** Pliki, których nie udało się pobrać — w notatce jest zamiast nich informacja. */
  problems: string[];
  aborted: boolean;
}

/** Notatnik i jego notatki (bez kosza) od najstarszej. */
export interface ExportGroup {
  item: NotebookItem;
  notes: NoteRecord[];
}

export interface NoteContent {
  title: string;
  blocks: BlockRecord[];
  tags: string[];
  /** Załączniki wstawione w treść, według id. */
  attachments: Map<string, AttachmentRecord>;
}

export class ExportSource {
  readonly result: ExportResult = { files: [], notes: 0, attachments: 0, problems: [], aborted: false };
  readonly total: number;
  private done = 0;

  private constructor(
    readonly deps: ExportDeps,
    readonly groups: ExportGroup[],
    private readonly tagNames: Map<string, string>,
    private readonly onProgress: (p: ExportProgress) => void,
    private readonly signal?: AbortSignal,
  ) {
    this.total = groups.reduce((sum, g) => sum + g.notes.length, 0);
  }

  static async open(notebookIds: string[], deps: ExportDeps, onProgress: (p: ExportProgress) => void, signal?: AbortSignal) {
    const { repo, db } = deps;
    const groups: ExportGroup[] = [];
    for (const item of (await repo.notebooks()).filter((n) => notebookIds.includes(n.notebook.id))) {
      const notes = await db.notes.where('notebookId').equals(item.notebook.id).filter((x) => !x.deleted && x.trashedAt === null).toArray();
      groups.push({ item, notes: notes.sort((a, b) => (a.createdAt < b.createdAt ? -1 : a.createdAt > b.createdAt ? 1 : 0)) });
    }
    const tagNames = new Map((await db.tags.toArray()).filter((t) => !t.deleted).map((t) => [t.id, t.name]));
    return new ExportSource(deps, groups, tagNames, onProgress, signal);
  }

  /** Przed każdą notatką: postęp i oddech dla interfejsu; false — użytkownik przerwał. */
  async next(name: string): Promise<boolean> {
    if (this.signal?.aborted) {
      this.result.aborted = true;
      return false;
    }
    if (this.done % 10 === 0) {
      this.onProgress({ name, done: this.done, total: this.total });
      await new Promise((r) => setTimeout(r, 0));
    }
    this.done++;
    return true;
  }

  finish(): ExportResult {
    this.onProgress({ name: '', done: this.done, total: this.total });
    return this.result;
  }

  async content(note: NoteRecord): Promise<NoteContent> {
    const { repo, db } = this.deps;
    const blocks = await repo.blocks(note.id);
    const used = new Set(blocks.map((b) => b.attachmentId).filter((id) => id !== null));
    const attachments = used.size === 0 ? []
      : (await db.attachments.where('noteId').equals(note.id).toArray()).filter((a) => !a.deleted && used.has(a.id));
    const links = await db.noteTags.where('noteId').equals(note.id).filter((t) => !t.deleted).toArray();
    return {
      title: await repo.noteTitle(note), blocks,
      tags: links.map((l) => this.tagNames.get(l.tagId)).filter((t): t is string => t !== undefined),
      attachments: new Map(attachments.map((a) => [a.id, a])),
    };
  }

  /** Bajty pliku z urządzenia albo z serwera; null — nie udało się (zapisane w `problems`). */
  async bytes(sha256: string, noteTitle: string, fileName: string, report = true): Promise<Uint8Array | null> {
    try {
      const blob = (await this.deps.db.files.get(sha256))?.data ?? (await this.deps.download(sha256));
      return new Uint8Array(await blob.arrayBuffer());
    } catch (e) {
      console.warn(`Eksport: brak pliku ${sha256}`, e);
      if (report) this.result.problems.push(`„${noteTitle || 'Bez tytułu'}”: ${fileName}`);
      return null;
    }
  }
}

/** Nazwa pliku bez znaków niedozwolonych w Windows i bez powtórzeń. */
export function exportFileName(name: string, extension: string, used: Set<string> = new Set()): string {
  const base = name.replace(/[<>:"/\\|?*\x00-\x1f]+/g, ' ').replace(/\s+/g, ' ').replace(/^[ .]+|[ .]+$/g, '').slice(0, 120) || 'Notatnik';
  let result = base;
  for (let i = 2; used.has(result.toLowerCase()); i++) result = `${base} (${i})`;
  used.add(result.toLowerCase());
  return `${result}.${extension}`;
}

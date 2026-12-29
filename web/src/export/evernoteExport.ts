import { md5, toHex } from '../core/md5';
import type { AppDb } from '../data/db';
import type { NotesRepo } from '../data/notesRepo';
import type { AttachmentRecord, NoteRecord } from '../data/records';
import {
  blocksToEnml, ENEX_FOOTER, enexHeader, noteToEnex, toBase64, type ExportMedia, type ExportResource,
} from './enexWriter';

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
  /** Po jednym pliku na notatnik (Evernote robi z pliku notatnik o tej samej nazwie); puste notatniki pominięte. */
  files: ExportedFile[];
  notes: number;
  attachments: number;
  /** Pliki, których nie udało się pobrać — w notatce jest zamiast nich informacja. */
  problems: string[];
  aborted: boolean;
}

/** Nazwa pliku z nazwy notatnika: bez znaków niedozwolonych w Windows i bez powtórzeń. */
export function enexFileName(notebook: string, used: Set<string>): string {
  const base = notebook.replace(/[<>:"/\\|?*\x00-\x1f]+/g, ' ').replace(/\s+/g, ' ').replace(/^[ .]+|[ .]+$/g, '').slice(0, 120) || 'Notatnik';
  let name = base;
  for (let i = 2; used.has(name.toLowerCase()); i++) name = `${base} (${i})`;
  used.add(name.toLowerCase());
  return `${name}.enex`;
}

/** Eksport notatników (bez kosza) do plików .enex. Oryginały plików, których nie ma na urządzeniu, pobiera z serwera. */
export async function exportNotebooks(
  notebookIds: string[],
  deps: { repo: NotesRepo; db: AppDb; download: (sha256: string) => Promise<Blob>; version: string },
  onProgress: (p: ExportProgress) => void = () => {},
  signal?: AbortSignal,
): Promise<ExportResult> {
  const { repo, db } = deps;
  const result: ExportResult = { files: [], notes: 0, attachments: 0, problems: [], aborted: false };
  const notebooks = (await repo.notebooks()).filter((n) => notebookIds.includes(n.notebook.id));
  const tagNames = new Map((await db.tags.toArray()).filter((t) => !t.deleted).map((t) => [t.id, t.name]));
  const byNotebook = new Map<string, NoteRecord[]>();
  for (const n of notebooks) {
    const notes = await db.notes.where('notebookId').equals(n.notebook.id).filter((x) => !x.deleted && x.trashedAt === null).toArray();
    byNotebook.set(n.notebook.id, notes.sort((a, b) => (a.createdAt < b.createdAt ? -1 : a.createdAt > b.createdAt ? 1 : 0)));
  }
  const total = [...byNotebook.values()].reduce((sum, notes) => sum + notes.length, 0);
  const usedNames = new Set<string>();
  let done = 0;

  /** Załączniki notatki: każdy plik raz, choćby był wstawiony kilka razy. */
  const load = async (title: string, attachments: AttachmentRecord[]) => {
    const media = new Map<string, ExportMedia>();
    const resources = new Map<string, ExportResource>();
    const bySha = new Map<string, ExportMedia>();
    for (const a of attachments) {
      let m = bySha.get(a.sha256);
      if (!m) {
        try {
          const blob = (await db.files.get(a.sha256))?.data ?? (await deps.download(a.sha256));
          const bytes = new Uint8Array(await blob.arrayBuffer());
          const hash = toHex(md5(bytes));
          m = { hash, mime: a.mimeType };
          resources.set(hash, { data: toBase64(bytes), mime: a.mimeType, fileName: a.fileName, width: a.width, height: a.height });
        } catch (e) {
          console.warn(`Eksport: brak pliku ${a.sha256}`, e);
          m = { missing: a.fileName };
          result.problems.push(`„${title || 'Bez tytułu'}”: ${a.fileName}`);
        }
        bySha.set(a.sha256, m);
      }
      media.set(a.id, m);
    }
    return { media, resources: [...resources.values()] };
  };

  for (const { notebook, name } of notebooks) {
    const notes = byNotebook.get(notebook.id)!;
    if (notes.length === 0) continue;
    // Każda notatka od razu jako Blob: przeglądarka może trzymać go na dysku zamiast w pamięci
    const parts: Blob[] = [new Blob([enexHeader(deps.version)])];
    for (const note of notes) {
      if (signal?.aborted) {
        result.aborted = true;
        return result;
      }
      if (done % 10 === 0) {
        onProgress({ name, done, total });
        await new Promise((r) => setTimeout(r, 0)); // oddech dla interfejsu
      }
      const blocks = await repo.blocks(note.id);
      const title = await repo.noteTitle(note);
      const used = new Set(blocks.map((b) => b.attachmentId));
      const attachments = used.size > (used.has(null) ? 1 : 0)
        ? (await db.attachments.where('noteId').equals(note.id).toArray()).filter((a) => !a.deleted && used.has(a.id)) : [];
      const { media, resources } = await load(title, attachments);
      const links = await db.noteTags.where('noteId').equals(note.id).filter((t) => !t.deleted).toArray();
      parts.push(new Blob(noteToEnex({
        title, created: note.createdAt, updated: note.editedAt, resources,
        tags: links.map((l) => tagNames.get(l.tagId)).filter((t): t is string => t !== undefined),
        enml: blocksToEnml(blocks, (id) => media.get(id ?? '') ?? { missing: 'załącznik' }),
      })));
      result.attachments += resources.length;
      done++;
    }
    parts.push(new Blob([ENEX_FOOTER]));
    result.files.push({ fileName: enexFileName(name, usedNames), notes: notes.length, data: new Blob(parts, { type: 'application/xml' }) });
    result.notes += notes.length;
  }
  onProgress({ name: '', done, total });
  return result;
}

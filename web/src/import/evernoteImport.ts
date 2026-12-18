import { FileTooLargeError, importFile, type ImportedFile } from '../data/attachments';
import type { AppDb } from '../data/db';
import type { ImportedBlock, ImportedNote, NotesRepo } from '../data/notesRepo';
import type { Mark } from '../data/records';
import { enexNotes, isEnex, type EnexNote, type EnexResource } from './enex';
import { enmlToBlocks } from './enml';

/** Limity serwera (PatchValidator): tekst linii, liczba formatowań, tytuł, nazwa notatnika. */
const MAX_TEXT = 100_000;
const MAX_MARKS = 2000;

/** Wielkość paczki zapisu: tyle notatek albo tyle linii (co pierwsze). */
const BATCH_NOTES = 100;
const BATCH_RECORDS = 5000;

export type ImportTarget = { kind: 'perFile' } | { kind: 'notebook'; id: string };

export interface ImportProgress {
  fileName: string;
  fileIndex: number;
  fileCount: number;
  done: number;
  total: number;
}

export interface ImportResult {
  notes: number;
  attachments: number;
  tags: number;
  tables: number;
  encrypted: number;
  /** Notatniki, do których trafiły notatki. */
  notebookIds: string[];
  /** Pliki, których nie dało się dołączyć (np. większe niż 100 MB), i pliki, które nie są eksportem Evernote. */
  problems: string[];
}

export class NotEnexError extends Error {
  constructor(readonly fileName: string) {
    super(`„${fileName}” nie jest plikiem eksportu Evernote (.enex)`);
  }
}

/** Nazwa notatnika z nazwy pliku: „Przepisy.enex” → „Przepisy”. */
export function notebookNameFor(fileName: string): string {
  const name = fileName.replace(/\.enex$/i, '').replace(/[_]+/g, ' ').trim();
  return (name || 'Evernote').slice(0, 200);
}

const EXT: Record<string, string> = {
  'image/jpeg': 'jpg', 'image/png': 'png', 'image/gif': 'gif', 'image/webp': 'webp', 'application/pdf': 'pdf',
  'audio/mpeg': 'mp3', 'audio/wav': 'wav', 'audio/amr': 'amr', 'text/plain': 'txt',
};

const countNotes = (text: string) => {
  let n = 0;
  for (let i = text.indexOf('<note>'); i >= 0; i = text.indexOf('<note>', i + 6)) n++;
  return n;
};

/** Linie i załączniki jednej notatki Evernote (pliki zapisuje w przeglądarce do wysłania). */
async function convertNote(db: AppDb, note: EnexNote, result: ImportResult): Promise<ImportedBlock[]> {
  const { blocks, stats } = enmlToBlocks(note.content);
  result.tables += stats.tables;
  result.encrypted += stats.encrypted;
  const byHash = new Map(note.resources.map((r) => [r.hash, r]));
  const used = new Set<string>();
  const files = new Map<string, ImportedFile | null>();

  const fileFor = async (r: EnexResource): Promise<ImportedFile | null> => {
    if (files.has(r.hash)) return files.get(r.hash)!;
    const name = r.fileName ?? `${r.mime.startsWith('image/') ? 'zdjecie' : 'plik'}.${EXT[r.mime] ?? 'bin'}`;
    let f: ImportedFile | null = null;
    try {
      f = await importFile(db, new File([r.data as BlobPart], name, { type: r.mime }));
      result.attachments++;
    } catch (e) {
      result.problems.push(e instanceof FileTooLargeError
        ? `„${note.title || 'Bez tytułu'}”: plik ${name} jest większy niż 100 MB — pominięty`
        : `„${note.title || 'Bez tytułu'}”: nie udało się dołączyć pliku ${name}`);
    }
    files.set(r.hash, f);
    return f;
  };

  const out: ImportedBlock[] = [];
  for (const b of blocks) {
    if (b.media !== undefined) {
      const r = byHash.get(b.media);
      if (!r) continue; // ENML wskazuje plik, którego nie ma w eksporcie
      used.add(r.hash);
      const file = await fileFor(r);
      if (file) out.push({ ...b, text: '', marks: [], file });
      continue;
    }
    const text = b.text.length > MAX_TEXT ? b.text.slice(0, MAX_TEXT) : b.text;
    const marks: Mark[] = b.marks
      .map((m) => ({ ...m, end: Math.min(m.end, text.length) }))
      .filter((m) => m.end > m.start)
      .slice(0, MAX_MARKS);
    out.push({ type: b.type, text, marks, level: b.level, indent: b.indent, checked: b.checked });
  }
  // Pliki dołączone do notatki, ale niewstawione w treść — na końcu
  for (const r of note.resources) {
    if (used.has(r.hash)) continue;
    used.add(r.hash);
    const file = await fileFor(r);
    if (file) out.push({ type: 'file', text: '', marks: [], level: null, indent: 0, checked: false, file });
  }
  // Artykuł zapisany z internetu — adres źródła na końcu
  const url = note.sourceUrl;
  if (url && /^https?:\/\//i.test(url) && url.length <= 2048 && !out.some((b) => b.text.includes(url))) {
    const label = 'Źródło: ';
    out.push({
      type: 'paragraph', text: label + url, level: null, indent: 0, checked: false,
      marks: [{ type: 'link', start: label.length, end: label.length + url.length, href: url }],
    });
  }
  return out;
}

/**
 * Import plików .enex: każdy plik do nowego notatnika o nazwie pliku (Evernote eksportuje notatnik
 * do jednego pliku) albo wszystko do wybranego notatnika. Notatki trafiają do kolejki synchronizacji.
 */
export async function importEnexFiles(
  files: File[],
  target: ImportTarget,
  deps: { repo: NotesRepo; db: AppDb },
  onProgress: (p: ImportProgress) => void = () => {},
  signal?: AbortSignal,
): Promise<ImportResult> {
  const result: ImportResult = { notes: 0, attachments: 0, tags: 0, tables: 0, encrypted: 0, notebookIds: [], problems: [] };
  const tagNames = new Set<string>();
  // Notatki zapisujemy paczkami (jeden zapis zbiorczy na paczkę) — zapis rekord po rekordzie był wąskim gardłem
  let batch: ImportedNote[] = [];
  let batchLines = 0;
  const flush = async () => {
    if (batch.length === 0) return;
    await deps.repo.importNotes(batch);
    result.notes += batch.length;
    batch = [];
    batchLines = 0;
  };
  try {
    for (let fi = 0; fi < files.length; fi++) {
      const file = files[fi];
      const text = await file.text();
      if (!isEnex(text)) {
        result.problems.push(new NotEnexError(file.name).message);
        continue;
      }
      const total = countNotes(text);
      const notebookId = target.kind === 'notebook' ? target.id : await deps.repo.createNotebook(notebookNameFor(file.name));
      if (!result.notebookIds.includes(notebookId)) result.notebookIds.push(notebookId);
      let done = 0;
      onProgress({ fileName: file.name, fileIndex: fi, fileCount: files.length, done, total });
      for (const note of enexNotes(text)) {
        if (signal?.aborted) return result;
        const blocks = await convertNote(deps.db, note, result);
        const title = note.title.replace(/\s+/g, ' ').trim().slice(0, 200) || null;
        batch.push({ notebookId, title, createdAt: note.created, editedAt: note.updated ?? note.created, blocks, tags: note.tags });
        batchLines += blocks.length + 1;
        note.tags.forEach((t) => tagNames.add(t.trim().toLowerCase()));
        done++;
        if (batch.length >= BATCH_NOTES || batchLines >= BATCH_RECORDS) await flush();
        // Pasek postępu i oddech dla interfejsu co kilka notatek
        if (done % 10 === 0 || done === total) {
          onProgress({ fileName: file.name, fileIndex: fi, fileCount: files.length, done, total });
          await new Promise((r) => setTimeout(r, 0));
        }
      }
      await flush();
    }
  } finally {
    // Także po przerwaniu: przetworzone notatki (ich pliki są już zapisane) trafiają do bazy
    await flush();
    result.tags = tagNames.size;
    deps.repo.changed();
  }
  return result;
}

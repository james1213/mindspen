import { sha256Hex } from '../core/hash';
import { openZip, type ZipReader } from '../core/zip';
import type { ImportedFile } from '../data/attachments';
import type { AppDb } from '../data/db';
import { describeNote, type ImportedBlock, type ImportedNote, type NotesRepo } from '../data/notesRepo';
import {
  filePath, MANIFEST, NativeFormatError, NOTES, parseManifest, parseNote, type NativeFile, type NativeManifest, type NativeNote,
} from './format';

/** ZIP zaczyna się od „PK” — tym różni się .mindspen od tekstowego .enex (nazwa pliku nie ma znaczenia). */
export async function isZip(file: Blob): Promise<boolean> {
  const [p, k] = new Uint8Array(await file.slice(0, 2).arrayBuffer());
  return p === 0x50 && k === 0x4b;
}

export interface NativeArchive {
  manifest: NativeManifest;
  notes: NativeNote[];
  /** Linie, których nie dało się odczytać. */
  damaged: number;
  read: ZipReader;
}

export async function openNative(file: Blob): Promise<NativeArchive> {
  const read = await openZip(file);
  const text = async (name: string) => {
    const bytes = await read(name);
    return bytes && new TextDecoder().decode(bytes);
  };
  const manifest = parseManifest((await text(MANIFEST)) ?? '');
  const lines = (await text(NOTES))?.split('\n').filter((l) => l.trim());
  if (!lines) throw new NativeFormatError('Plik jest uszkodzony albo niepełny');
  const notes = lines.map(parseNote).filter((n) => n !== null);
  return { manifest, notes, damaged: lines.length - notes.length, read };
}

/**
 * Notatniki z pliku → notatniki tutaj: Skrzynka do Skrzynki, a pozostałe do notatnika o tym samym id albo nazwie,
 * o ile wolno mi w nim pisać; brakujące są tworzone. Zwraca też notatnik dla notatek bez poprawnego notatnika.
 */
export async function matchNotebooks(manifest: NativeManifest, repo: NotesRepo): Promise<{ ids: Map<string, string>; fallback: string }> {
  const mine = (await repo.notebooks()).filter((n) => n.role !== 'viewer');
  const fallback = mine.find((n) => n.notebook.kind === 'inbox')?.notebook.id;
  if (!fallback) throw new Error('Brak Skrzynki');
  const ids = new Map<string, string>();
  const taken = new Set<string>();
  const regular = mine.filter((n) => n.notebook.kind !== 'inbox');
  for (const nb of manifest.notebooks) {
    let id = nb.inbox ? fallback : undefined;
    id ??= regular.find((n) => n.notebook.id === nb.id)?.notebook.id;
    // Dwa notatniki o tej samej nazwie w pliku nie mogą skleić się w jeden
    id ??= regular.find((n) => !taken.has(n.notebook.id) && n.name.localeCompare(nb.name, 'pl', { sensitivity: 'accent' }) === 0)?.notebook.id;
    id ??= await repo.createNotebook(nb.name, nb.icon ?? null);
    taken.add(id);
    ids.set(nb.id, id);
  }
  return { ids, fallback };
}

/** Rozpoznaje notatki, które już tu są: to samo id albo ta sama chwila utworzenia i tytuł (kopia z wcześniejszego importu). */
export async function existingNotes(db: AppDb, repo: NotesRepo): Promise<(n: NativeNote) => boolean> {
  const live = await db.notes.filter((n) => !n.deleted && n.trashedAt === null).toArray();
  const ids = new Set(live.map((n) => n.id));
  const keys = new Set<string>();
  // Chwila jako liczba: ta sama data bywa zapisana jako „…:05.000Z” i „…:05Z” (tak odsyła ją serwer)
  for (const n of live) keys.add(`${Date.parse(n.createdAt)}|${await repo.noteTitle(n)}`);
  const title = (n: NativeNote) =>
    describeNote(n.title ?? null, n.blocks.map((b) => ({ type: b.type ?? 'paragraph', text: b.text ?? '' }))).title;
  return (n) => ids.has(n.id) || keys.has(`${Date.parse(n.createdAt)}|${title(n)}`);
}

/** Zapisuje załącznik bez żadnych zmian (importFile zmniejszyłby zdjęcie jeszcze raz) i dodaje do wysyłki. */
async function storeFile(db: AppDb, read: ZipReader, f: NativeFile, isImage: boolean): Promise<ImportedFile | null> {
  const store = async (sha256: string): Promise<number | null> => {
    const bytes = await read(filePath(sha256));
    if (!bytes || (await sha256Hex(bytes.buffer as ArrayBuffer)) !== sha256) return null;
    const now = Date.now();
    await db.transaction('rw', db.files, db.uploads, async () => {
      await db.files.put({ sha256, data: new Blob([bytes as BlobPart]), addedAt: now });
      await db.uploads.put({ sha256, addedAt: now });
    });
    return bytes.length;
  };
  const size = await store(f.sha256);
  if (size === null) return null;
  const thumbnail = f.thumbnail && (await store(f.thumbnail)) !== null ? f.thumbnail : null;
  return {
    isImage, sha256: f.sha256, mimeType: f.mimeType, fileName: f.fileName, size,
    width: f.width ?? null, height: f.height ?? null, thumbnailSha256: thumbnail,
  };
}

/** Notatka z pliku gotowa do zapisu; brakujące pliki zgłasza przez `onMissing`. */
export async function toImportedNote(
  note: NativeNote, notebookId: string, db: AppDb, read: ZipReader, onFile: () => void, onMissing: (fileName: string) => void,
): Promise<ImportedNote> {
  const blocks: ImportedBlock[] = [];
  for (const b of note.blocks) {
    const line: ImportedBlock = {
      type: b.type ?? 'paragraph', text: b.text ?? '', marks: b.marks ?? [], level: b.level ?? null, indent: b.indent ?? 0,
      checked: b.checked ?? false, language: b.language ?? null, group: b.group, conflictOf: b.conflictOf,
    };
    if (b.file) {
      const file = await storeFile(db, read, b.file, b.type === 'image');
      if (file) {
        line.file = file;
        onFile();
      } else {
        // Linia zostaje, żeby było widać, że czegoś brakuje
        line.type = 'paragraph';
        line.text = `[Brak pliku: ${b.file.fileName}]${line.text ? ` ${line.text}` : ''}`;
        line.marks = [];
        onMissing(b.file.fileName);
      }
    }
    blocks.push(line);
  }
  return {
    notebookId, title: note.title ?? null, pinned: note.pinned, createdAt: note.createdAt, editedAt: note.editedAt, blocks, tags: note.tags ?? [],
  };
}

import { md5, toHex } from '../core/md5';
import { ExportSource, exportFileName, type ExportDeps, type ExportProgress, type ExportResult, type NoteContent } from './collect';
import { blocksToEnml, ENEX_FOOTER, enexHeader, noteToEnex, toBase64, type ExportMedia, type ExportResource } from './enexWriter';

/**
 * Eksport do Evernote: plik .enex na każdy niepusty notatnik (Evernote robi z pliku notatnik o tej samej nazwie).
 * Bloków i przypięć ten format nie zna — pełny zapis to native/nativeExport.ts.
 */
export async function exportToEnex(
  notebookIds: string[], deps: ExportDeps, onProgress: (p: ExportProgress) => void = () => {}, signal?: AbortSignal,
): Promise<ExportResult> {
  const source = await ExportSource.open(notebookIds, deps, onProgress, signal);
  const { result } = source;

  /** Załączniki notatki: każdy plik raz, choćby był wstawiony kilka razy. */
  const load = async ({ title, attachments }: NoteContent) => {
    const media = new Map<string, ExportMedia>();
    const resources: ExportResource[] = [];
    const bySha = new Map<string, ExportMedia>();
    for (const a of attachments.values()) {
      let m = bySha.get(a.sha256);
      if (!m) {
        const bytes = await source.bytes(a.sha256, title, a.fileName);
        if (bytes) {
          m = { hash: toHex(md5(bytes)), mime: a.mimeType };
          resources.push({ data: toBase64(bytes), mime: a.mimeType, fileName: a.fileName, width: a.width, height: a.height });
        } else m = { missing: a.fileName };
        bySha.set(a.sha256, m);
      }
      media.set(a.id, m);
    }
    return { media, resources };
  };

  const usedNames = new Set<string>();
  for (const { item, notes } of source.groups) {
    if (notes.length === 0) continue;
    // Każda notatka od razu jako Blob: przeglądarka może trzymać go na dysku zamiast w pamięci
    const parts: Blob[] = [new Blob([enexHeader(deps.version)])];
    for (const note of notes) {
      if (!(await source.next(item.name))) return result;
      const content = await source.content(note);
      const { media, resources } = await load(content);
      parts.push(new Blob(noteToEnex({
        title: content.title, created: note.createdAt, updated: note.editedAt, resources, tags: content.tags,
        enml: blocksToEnml(content.blocks, (id) => media.get(id ?? '') ?? { missing: 'załącznik' }),
      })));
      result.attachments += resources.length;
    }
    parts.push(new Blob([ENEX_FOOTER]));
    result.files.push({
      fileName: exportFileName(item.name, 'enex', usedNames), notes: notes.length, data: new Blob(parts, { type: 'application/xml' }),
    });
    result.notes += notes.length;
  }
  return source.finish();
}

import { ZipWriter } from '../core/zip';
import type { BlockRecord } from '../data/records';
import { ExportSource, exportFileName, type ExportDeps, type ExportProgress, type ExportResult, type NoteContent } from '../export/collect';
import { filePath, FORMAT_VERSION, MANIFEST, NOTES, type NativeBlock, type NativeFile, type NativeManifest, type NativeNote } from './format';

/** Linie notatki bez pól domyślnych; grupy i kopie konfliktowe numerami zamiast identyfikatorów. */
export function toNativeBlocks({ blocks, attachments }: Pick<NoteContent, 'blocks' | 'attachments'>): NativeBlock[] {
  const groups = new Map<string, number>();
  const index = new Map(blocks.map((b, i) => [b.id, i]));
  return blocks.map((b: BlockRecord): NativeBlock => {
    const out: NativeBlock = {};
    if (b.type !== 'paragraph') out.type = b.type;
    if (b.text) out.text = b.text;
    if (b.marks.length > 0) out.marks = b.marks;
    if (b.level !== null) out.level = b.level;
    if (b.indent) out.indent = b.indent;
    if (b.checked) out.checked = true;
    if (b.language) out.language = b.language;
    if (b.groupId) {
      if (!groups.has(b.groupId)) groups.set(b.groupId, groups.size + 1);
      out.group = groups.get(b.groupId);
    }
    const original = b.conflictOf ? index.get(b.conflictOf) : undefined;
    if (original !== undefined) out.conflictOf = original;
    const a = b.attachmentId ? attachments.get(b.attachmentId) : undefined;
    if (a) {
      const file: NativeFile = { sha256: a.sha256, mimeType: a.mimeType, fileName: a.fileName, size: a.size };
      if (a.width !== null) file.width = a.width;
      if (a.height !== null) file.height = a.height;
      if (a.thumbnailSha256) file.thumbnail = a.thumbnailSha256;
      out.file = file;
    }
    return out;
  });
}

/** Pełny eksport do jednego pliku .mindspen: wszystkie wybrane notatniki, także puste. */
export async function exportToNative(
  notebookIds: string[], deps: ExportDeps, onProgress: (p: ExportProgress) => void = () => {}, signal?: AbortSignal,
): Promise<ExportResult> {
  const source = await ExportSource.open(notebookIds, deps, onProgress, signal);
  const { result, groups } = source;
  const now = new Date();
  const zip = new ZipWriter(now);
  const encode = (s: string) => new TextEncoder().encode(s);
  const manifest: NativeManifest = {
    format: 'mindspen', version: FORMAT_VERSION, app: deps.version, exportedAt: now.toISOString(), notes: source.total,
    notebooks: groups.map(({ item }) => ({
      id: item.notebook.id, name: item.name,
      ...(item.notebook.kind === 'inbox' ? { inbox: true } : {}), ...(item.notebook.icon ? { icon: item.notebook.icon } : {}),
    })),
  };
  zip.add(MANIFEST, encode(JSON.stringify(manifest, null, 2)));

  const lines: string[] = [];
  const added = new Set<string>();
  for (const { item, notes } of groups) {
    for (const note of notes) {
      if (!(await source.next(item.name))) return result;
      const content = await source.content(note);
      const out: NativeNote = {
        id: note.id, notebook: item.notebook.id, ...(note.title ? { title: note.title } : {}), ...(note.pinned ? { pinned: true } : {}),
        createdAt: note.createdAt, editedAt: note.editedAt, ...(content.tags.length > 0 ? { tags: content.tags } : {}),
        blocks: toNativeBlocks(content),
      };
      lines.push(`${JSON.stringify(out)}\n`);
      for (const a of content.attachments.values()) {
        for (const sha of [a.sha256, a.thumbnailSha256]) {
          if (!sha || added.has(sha)) continue;
          added.add(sha);
          // Bez miniatury notatka jest nadal kompletna — nie ma czego zgłaszać
          const bytes = await source.bytes(sha, content.title, a.fileName, sha === a.sha256);
          if (!bytes) continue;
          zip.add(filePath(sha), bytes);
          if (sha === a.sha256) result.attachments++;
        }
      }
      result.notes++;
    }
  }
  zip.add(NOTES, encode(lines.join('')));
  const name = groups.length === 1 ? groups[0].item.name : `Mind's Pen ${localDate(now)}`;
  if (groups.length > 0) {
    result.files.push({ fileName: exportFileName(name, 'mindspen'), notes: result.notes, data: zip.finish('application/octet-stream') });
  }
  return source.finish();
}

const localDate = (d: Date) => [d.getFullYear(), d.getMonth() + 1, d.getDate()].map((x) => String(x).padStart(2, '0')).join('-');

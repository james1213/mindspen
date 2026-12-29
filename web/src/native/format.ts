import { normalizeMarks } from '../core/marks';
import { MARK_VALUES, type BlockType, type Mark, type MarkType } from '../data/records';

/*
 * Format .mindspen — pełny zapis notatek (opis: web/FORMAT.md). ZIP z trzema rzeczami:
 *   mindspen.json    — wersja formatu i lista notatników,
 *   notes.ndjson     — po jednej notatce w linii,
 *   files/<sha256>   — oryginały i miniatury załączników.
 * Pola z wartością domyślną są pomijane.
 */

export const FORMAT_VERSION = 1;
export const MANIFEST = 'mindspen.json';
export const NOTES = 'notes.ndjson';
export const filePath = (sha256: string) => `files/${sha256}`;

export interface NativeManifest {
  format: 'mindspen';
  version: number;
  app: string;
  exportedAt: string;
  notes: number;
  notebooks: NativeNotebook[];
}

export interface NativeNotebook {
  id: string;
  name: string;
  /** Skrzynka — przy imporcie trafia do Skrzynki. */
  inbox?: boolean;
  icon?: string;
}

export interface NativeNote {
  id: string;
  notebook: string;
  title?: string;
  pinned?: boolean;
  createdAt: string;
  editedAt: string;
  tags?: string[];
  blocks: NativeBlock[];
}

export interface NativeBlock {
  type?: BlockType;
  text?: string;
  marks?: Mark[];
  level?: number;
  indent?: number;
  checked?: boolean;
  language?: string;
  /** Numer grupy w notatce: sąsiednie linie z tym samym numerem to jeden przesuwany blok. */
  group?: number;
  /** Kopia konfliktowa: numer linii (od 0), której dotyczy. */
  conflictOf?: number;
  file?: NativeFile;
}

export interface NativeFile {
  sha256: string;
  mimeType: string;
  fileName: string;
  size: number;
  width?: number;
  height?: number;
  thumbnail?: string;
}

export class NativeFormatError extends Error {}

// ------------------------------------------------------------------ odczyt z kontrolą
// Plik mógł powstać gdzie indziej albo być zmieniony ręcznie, a serwer odrzuca rekord z jednym złym polem w całości
// (PatchValidator) — dlatego każde pole sprowadzamy do dozwolonej wartości.

type Raw = Record<string, unknown>;
const obj = (v: unknown): Raw => (typeof v === 'object' && v !== null && !Array.isArray(v) ? (v as Raw) : {});
const list = (v: unknown): unknown[] => (Array.isArray(v) ? v : []);
const str = (v: unknown, max: number): string | undefined => (typeof v === 'string' && v !== '' ? v.slice(0, max) : undefined);
const int = (v: unknown, min: number, max: number): number | undefined =>
  (typeof v === 'number' && Number.isFinite(v) ? Math.min(max, Math.max(min, Math.trunc(v))) : undefined);
const sha = (v: unknown): string | undefined => (typeof v === 'string' && /^[0-9a-f]{64}$/.test(v) ? v : undefined);
const date = (v: unknown): string | undefined => {
  const d = typeof v === 'string' ? new Date(v) : null;
  return d && !Number.isNaN(d.getTime()) && d.getUTCFullYear() >= 1 && d.getUTCFullYear() <= 9999 ? d.toISOString() : undefined;
};

const TYPES = new Set<string>(['paragraph', 'heading', 'bullet', 'numbered', 'checkbox', 'quote', 'code', 'divider', 'image', 'file']);
const FLAGS = new Set<string>(['bold', 'italic', 'underline', 'strike', 'code', 'highlight']);
const MAX_TEXT = 100_000;
const MAX_MARKS = 2000;

export function parseManifest(json: string): NativeManifest {
  let raw: Raw;
  try {
    raw = obj(JSON.parse(json));
  } catch {
    raw = {};
  }
  if (raw.format !== 'mindspen' || typeof raw.version !== 'number') throw new NativeFormatError('To nie jest plik Mind\'s Pen');
  if (raw.version > FORMAT_VERSION) {
    throw new NativeFormatError('Plik pochodzi z nowszej wersji aplikacji. Zaktualizuj Mind\'s Pen i spróbuj ponownie');
  }
  return {
    format: 'mindspen', version: raw.version, app: str(raw.app, 50) ?? '', exportedAt: date(raw.exportedAt) ?? '',
    notes: int(raw.notes, 0, Number.MAX_SAFE_INTEGER) ?? 0,
    notebooks: list(raw.notebooks).map(obj).flatMap((n) => {
      const id = str(n.id, 100);
      return id ? [{ id, name: str(n.name, 200)?.trim() || 'Notatnik', inbox: n.inbox === true, icon: str(n.icon, 16) }] : [];
    }),
  };
}

function parseMarks(v: unknown, length: number): Mark[] {
  const marks = list(v).map(obj).flatMap((m): Mark[] => {
    const start = int(m.start, 0, length);
    const end = int(m.end, 0, length);
    if (start === undefined || end === undefined || end <= start || typeof m.type !== 'string') return [];
    const type = m.type as MarkType;
    if (FLAGS.has(type)) return [{ type, start, end }];
    if (type === 'link') {
      const href = typeof m.href === 'string' && m.href.length <= 2048 && /^(https?:|mailto:|tel:|ftp:)/i.test(m.href) ? m.href : undefined;
      return href ? [{ type, start, end, href }] : [];
    }
    const allowed: readonly string[] | undefined = Object.hasOwn(MARK_VALUES, type) ? MARK_VALUES[type as keyof typeof MARK_VALUES] : undefined;
    return allowed && typeof m.value === 'string' && allowed.includes(m.value) ? [{ type, start, end, value: m.value }] : [];
  });
  return normalizeMarks(marks).slice(0, MAX_MARKS);
}

function parseBlock(v: unknown): NativeBlock {
  const b = obj(v);
  const text = typeof b.text === 'string' ? b.text.slice(0, MAX_TEXT) : '';
  const f = obj(b.file);
  const sha256 = sha(f.sha256);
  let type = (typeof b.type === 'string' && TYPES.has(b.type) ? b.type : 'paragraph') as BlockType;
  if ((type === 'image' || type === 'file') && !sha256) type = 'paragraph';
  const isFile = type === 'image' || type === 'file';
  return {
    type, text, marks: parseMarks(b.marks, text.length),
    level: type === 'heading' ? int(b.level, 1, 3) ?? 1 : undefined,
    indent: int(b.indent, 0, 6), checked: b.checked === true, language: str(b.language, 32),
    group: int(b.group, 0, Number.MAX_SAFE_INTEGER), conflictOf: int(b.conflictOf, 0, Number.MAX_SAFE_INTEGER),
    file: isFile && sha256 ? {
      sha256, mimeType: str(f.mimeType, 255) ?? 'application/octet-stream', fileName: str(f.fileName, 255) ?? 'plik',
      size: int(f.size, 0, Number.MAX_SAFE_INTEGER) ?? 0, width: int(f.width, 0, 2 ** 31 - 1), height: int(f.height, 0, 2 ** 31 - 1),
      thumbnail: sha(f.thumbnail),
    } : undefined,
  };
}

/** Jedna linia notes.ndjson; null — uszkodzona. */
export function parseNote(json: string): NativeNote | null {
  let raw: Raw;
  try {
    raw = obj(JSON.parse(json));
  } catch {
    return null;
  }
  if (!Array.isArray(raw.blocks)) return null;
  const now = new Date().toISOString();
  const createdAt = date(raw.createdAt) ?? now;
  return {
    id: str(raw.id, 100) ?? '', notebook: str(raw.notebook, 100) ?? '', title: str(raw.title, 200), pinned: raw.pinned === true,
    createdAt, editedAt: date(raw.editedAt) ?? createdAt,
    tags: list(raw.tags).filter((t): t is string => typeof t === 'string'),
    blocks: raw.blocks.map(parseBlock),
  };
}

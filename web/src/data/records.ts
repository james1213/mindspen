/*
 * Synchronizowane rekordy — kształt jak w api/openapi.yaml. Rekordy trzymamy jako zwykłe obiekty JSON:
 * `version` to ostatnia wersja znana z serwera (0 = jeszcze niewysłany); lokalne, niewysłane zmiany
 * są już naniesione na pola i czekają w outboxie.
 */

export type Entity = 'notebook' | 'notebookMember' | 'note' | 'block' | 'tag' | 'noteTag' | 'attachment' | 'noteMember';
/** Rekordy, które klient może zmieniać (członkostwa zmienia tylko serwer, przez /notebooks i /notes). */
export type EditableEntity = Exclude<Entity, 'notebookMember' | 'noteMember'>;
export type MarkType = 'bold' | 'italic' | 'underline' | 'strike' | 'code' | 'highlight' | 'link' | 'color' | 'font' | 'size';

/** Formatowanie z wartością (`value`) i jego dozwolone wartości — api/README.md, rozdział 4. */
export const MARK_VALUES = {
  color: ['red', 'orange', 'yellow', 'green', 'blue', 'purple', 'gray'],
  font: ['serif', 'mono', 'hand'],
  size: ['small', 'large', 'huge'],
} as const;
export type ValueMarkType = keyof typeof MARK_VALUES;
export type BlockType =
  | 'paragraph' | 'heading' | 'bullet' | 'numbered' | 'checkbox' | 'quote' | 'code' | 'divider' | 'image' | 'file';

export interface Mark {
  type: MarkType;
  start: number;
  end: number;
  href?: string;
  /** Tylko dla `color`, `font`, `size`. */
  value?: string;
}

export interface Meta {
  id: string;
  entity: Entity;
  version: number;
  seq: number;
  createdAt: string;
  createdBy: string;
  updatedAt: string;
  updatedBy: string;
  deleted: boolean;
}

export interface NotebookRecord extends Meta {
  entity: 'notebook';
  kind: 'inbox' | 'regular';
  name: string;
  icon: string | null;
  ownerId: string;
}

export interface NotebookMemberRecord extends Meta {
  entity: 'notebookMember';
  notebookId: string;
  userId: string;
  role: 'owner' | 'editor' | 'viewer';
  displayName: string;
}

/** Dostęp do pojedynczej notatki (api/README.md, rozdział 5). */
export interface NoteMemberRecord extends Meta {
  entity: 'noteMember';
  noteId: string;
  userId: string;
  role: 'editor' | 'viewer';
  displayName: string;
  /** Kto udostępnił. */
  ownerName: string;
}

export interface NoteRecord extends Meta {
  entity: 'note';
  notebookId: string;
  /** Tytuł nadany przez użytkownika; null = tytułem jest pierwsza niepusta linijka. */
  title: string | null;
  pinned: boolean;
  trashedAt: string | null;
  editedAt: string;
}

export interface BlockRecord extends Meta {
  entity: 'block';
  noteId: string;
  position: string;
  type: BlockType;
  text: string;
  marks: Mark[];
  level: number | null;
  indent: number;
  checked: boolean;
  language: string | null;
  attachmentId: string | null;
  conflictOf: string | null;
  /** Grupa linii („blok” w interfejsie), przesuwana w całości; null = zwykły ciągły tekst. */
  groupId: string | null;
  contentVersion: number;
}

export interface TagRecord extends Meta {
  entity: 'tag';
  ownerId: string;
  name: string;
}

export interface NoteTagRecord extends Meta {
  entity: 'noteTag';
  ownerId: string;
  noteId: string;
  tagId: string;
}

export interface AttachmentRecord extends Meta {
  entity: 'attachment';
  noteId: string;
  sha256: string;
  mimeType: string;
  fileName: string;
  size: number;
  width: number | null;
  height: number | null;
  thumbnailSha256: string | null;
}

export type AnyRecord =
  | NotebookRecord | NotebookMemberRecord | NoteRecord | BlockRecord | TagRecord | NoteTagRecord | AttachmentRecord
  | NoteMemberRecord;

/** Łatka: pole nieobecne = bez zmian, `null` = ustaw null (api/README.md). */
export type Patch = Record<string, unknown>;

/** Zmiana czekająca na wysłanie (api/README.md, rozdział 6.3). */
export interface OutboxEntry {
  opId: string;
  entity: Entity;
  recordId: string;
  baseVersion: number;
  patch: Patch;
  /** 1 = wysłana co najmniej raz, wynik jeszcze nieznany — nie wolno jej już zmieniać (IndexedDB nie indeksuje wartości logicznych). */
  inFlight: 0 | 1;
  /** Kolejność wysyłki (FIFO). */
  order: number;
}

/** Pola dozwolone w łatkach (schematy *Patch w openapi.yaml). */
export const PATCH_FIELDS: Record<EditableEntity, readonly string[]> = {
  notebook: ['name', 'icon', 'createdAt', 'deleted'],
  note: ['notebookId', 'title', 'pinned', 'trashedAt', 'editedAt', 'createdAt', 'deleted'],
  block: [
    'noteId', 'position', 'type', 'text', 'marks', 'level', 'indent', 'checked', 'language',
    'attachmentId', 'conflictOf', 'groupId', 'createdAt', 'deleted',
  ],
  tag: ['name', 'createdAt', 'deleted'],
  noteTag: ['noteId', 'tagId', 'createdAt', 'deleted'],
  attachment: [
    'noteId', 'sha256', 'mimeType', 'fileName', 'size', 'width', 'height', 'thumbnailSha256', 'createdAt', 'deleted',
  ],
};

/** Wartości domyślne pól (jak w modelu Androida) — uzupełniane przy tworzeniu i przy odczycie z serwera. */
const DEFAULTS: Record<Entity, Record<string, unknown>> = {
  notebook: { kind: 'regular', icon: null },
  notebookMember: {},
  note: { title: null, pinned: false, trashedAt: null },
  block: {
    type: 'paragraph', text: '', marks: [], level: null, indent: 0, checked: false, language: null,
    attachmentId: null, conflictOf: null, groupId: null, contentVersion: 0,
  },
  tag: {},
  noteTag: {},
  attachment: { width: null, height: null, thumbnailSha256: null },
  noteMember: {},
};

export function withDefaults<T extends AnyRecord>(record: Record<string, unknown>): T {
  const entity = record.entity as Entity;
  return { version: 0, seq: 0, deleted: false, ...DEFAULTS[entity], ...record } as T;
}

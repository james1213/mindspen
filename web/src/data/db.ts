import Dexie, { type EntityTable, type Table } from 'dexie';
import type {
  AttachmentRecord, BlockRecord, Entity, NoteMemberRecord, NoteRecord, NoteTagRecord, NotebookMemberRecord, NotebookRecord,
  OutboxEntry, TagRecord,
} from './records';

/** Indeks wyszukiwania: słowa bloku po ujednoliceniu (textFold.ts) — szukamy po prefiksach słów. */
export interface SearchEntry {
  blockId: string;
  noteId: string;
  words: string[];
}

/** Plik w pamięci przeglądarki (oryginał albo miniatura), adresowany skrótem SHA-256 jak na serwerze. */
export interface FileEntry {
  sha256: string;
  data: Blob;
  addedAt: number;
}

/** Plik dodany na tym urządzeniu, który trzeba jeszcze wysłać na serwer (przed rekordem załącznika). */
export interface UploadEntry {
  sha256: string;
  addedAt: number;
}

export interface MetaEntry {
  key: string;
  value: string;
}

/** Lokalna baza w przeglądarce (IndexedDB) — odpowiednik bazy Room na Androidzie. Każda osoba ma swoją (userData.ts). */
export class AppDb extends Dexie {
  notebooks!: EntityTable<NotebookRecord, 'id'>;
  members!: EntityTable<NotebookMemberRecord, 'id'>;
  notes!: EntityTable<NoteRecord, 'id'>;
  blocks!: EntityTable<BlockRecord, 'id'>;
  tags!: EntityTable<TagRecord, 'id'>;
  noteTags!: EntityTable<NoteTagRecord, 'id'>;
  attachments!: EntityTable<AttachmentRecord, 'id'>;
  noteMembers!: EntityTable<NoteMemberRecord, 'id'>;
  outbox!: EntityTable<OutboxEntry, 'opId'>;
  search!: EntityTable<SearchEntry, 'blockId'>;
  meta!: EntityTable<MetaEntry, 'key'>;
  files!: EntityTable<FileEntry, 'sha256'>;
  uploads!: EntityTable<UploadEntry, 'sha256'>;

  constructor(name: string) {
    super(name);
    this.version(1).stores({
      notebooks: 'id',
      members: 'id, notebookId, userId',
      notes: 'id, notebookId',
      blocks: 'id, [noteId+position]',
      tags: 'id',
      noteTags: 'id, noteId, tagId',
      attachments: 'id, noteId',
      outbox: 'opId, [entity+recordId], order',
      search: 'blockId, noteId, *words',
      meta: 'key',
    });
    // 0.2: zdjęcia i załączniki
    this.version(2).stores({ files: 'sha256', uploads: 'sha256' });
    // 0.9.15: udostępnianie pojedynczych notatek
    this.version(3).stores({ noteMembers: 'id, noteId, userId' });
  }

  /** Tabela dla rodzaju rekordu. */
  table_(entity: Entity): Table<Record<string, unknown>, string> {
    const map: Record<Entity, Table> = {
      notebook: this.notebooks,
      notebookMember: this.members,
      note: this.notes,
      block: this.blocks,
      tag: this.tags,
      noteTag: this.noteTags,
      attachment: this.attachments,
      noteMember: this.noteMembers,
    };
    return map[entity] as unknown as Table<Record<string, unknown>, string>;
  }

  /** Wszystkie tabele z danymi synchronizacji (do transakcji). */
  get syncTables(): Table[] {
    return [
      this.notebooks, this.members, this.notes, this.blocks, this.tags, this.noteTags, this.attachments, this.noteMembers,
      this.outbox, this.search, this.meta, this.uploads,
    ];
  }
}

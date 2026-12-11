import Dexie, { type EntityTable, type Table } from 'dexie';
import type {
  AttachmentRecord, BlockRecord, Entity, NoteRecord, NoteTagRecord, NotebookMemberRecord, NotebookRecord,
  OutboxEntry, TagRecord,
} from './records';

/** Indeks wyszukiwania: słowa bloku po ujednoliceniu (textFold.ts) — szukamy po prefiksach słów. */
export interface SearchEntry {
  blockId: string;
  noteId: string;
  words: string[];
}

export interface MetaEntry {
  key: string;
  value: string;
}

/** Lokalna baza w przeglądarce (IndexedDB) — odpowiednik bazy Room na Androidzie. */
export class AppDb extends Dexie {
  notebooks!: EntityTable<NotebookRecord, 'id'>;
  members!: EntityTable<NotebookMemberRecord, 'id'>;
  notes!: EntityTable<NoteRecord, 'id'>;
  blocks!: EntityTable<BlockRecord, 'id'>;
  tags!: EntityTable<TagRecord, 'id'>;
  noteTags!: EntityTable<NoteTagRecord, 'id'>;
  attachments!: EntityTable<AttachmentRecord, 'id'>;
  outbox!: EntityTable<OutboxEntry, 'opId'>;
  search!: EntityTable<SearchEntry, 'blockId'>;
  meta!: EntityTable<MetaEntry, 'key'>;

  constructor(name = 'mindspen') {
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
    };
    return map[entity] as unknown as Table<Record<string, unknown>, string>;
  }

  /** Wszystkie tabele z danymi synchronizacji (do transakcji). */
  get syncTables(): Table[] {
    return [
      this.notebooks, this.members, this.notes, this.blocks, this.tags, this.noteTags, this.attachments,
      this.outbox, this.search, this.meta,
    ];
  }
}

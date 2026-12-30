import { detectShortcut } from '../core/blockShortcuts';
import { keyBetween } from '../core/fractionalIndex';
import { noteTagId, uuidv7 } from '../core/ids';
import { words } from '../core/textFold';
import type { LocalStore } from './localStore';
import type { ImportedFile } from './attachments';
import type { AttachmentRecord, BlockRecord, BlockType, Mark, NoteRecord, NotebookRecord, Patch } from './records';

/** Notatka z importu (Evernote albo plik .mindspen). */
export interface ImportedNote {
  notebookId: string;
  title: string | null;
  pinned?: boolean;
  createdAt: string | null;
  editedAt: string | null;
  blocks: ImportedBlock[];
  tags: string[];
}

/** Linia notatki z importu; `file` — załącznik (plik już zapisany w bazie). */
export interface ImportedBlock {
  type: BlockType;
  text: string;
  marks: Mark[];
  level: number | null;
  indent: number;
  checked: boolean;
  file?: ImportedFile;
  language?: string | null;
  /** Numer grupy w notatce: sąsiednie linie z tym samym numerem to jeden przesuwany blok. */
  group?: number;
  /** Kopia konfliktowa: numer linii (od 0), której dotyczy. */
  conflictOf?: number;
}

export interface NoteListItem {
  note: NoteRecord;
  title: string;
  preview: string;
  /** Nazwa notatnika (pokazywana w widoku „Wszystkie notatki”, gdy to nie Skrzynka). */
  notebookName?: string;
  /** Notatnik z `notebookName` jest udostępniony. */
  notebookShared?: boolean;
  /** Notatka udostępniona pojedynczo. */
  sharing?: NoteSharing;
}

/** Kto ma dostęp do pojedynczej notatki (poza osobami z notatnika). */
export interface NoteSharing {
  /** Moja rola, gdy to mnie ktoś ją udostępnił. */
  mine?: 'editor' | 'viewer';
  /** Kto udostępnił. */
  ownerName: string;
  /** Komu. */
  people: string[];
}

/** Co wolno mi zrobić z notatką: suma roli w notatniku i dostępu do samej notatki. */
export interface NoteAccess {
  /** Zmieniać treść i tytuł. */
  edit: boolean;
  /** Przenosić, przypinać, wyrzucać do kosza (tylko przez notatnik). */
  manage: boolean;
  /** Udostępniać (właściciel notatnika). */
  share: boolean;
  sharing?: NoteSharing;
  /** Widzę ją tylko dlatego, że ktoś mi ją udostępnił — jej notatnika nie znam. */
  sharedWithMe: boolean;
}

export type Role = 'owner' | 'editor' | 'viewer';

/** Notatnik na liście, z moją rolą i informacją, czy jest udostępniony innym. */
export interface NotebookItem {
  notebook: NotebookRecord;
  name: string;
  role: Role;
  shared: boolean;
  /** Notatnik jeszcze nie dotarł na serwer (nie da się go udostępnić). */
  synced: boolean;
}

/** Co pokazuje lista: wszystkie notatki, udostępnione mi pojedynczo, jeden notatnik albo kosz. */
export type NoteFilter = { kind: 'all' } | { kind: 'shared' } | { kind: 'notebook'; id: string } | { kind: 'trash' };

/** Notatki dłużej w koszu klient usuwa na zawsze (api/README.md, rozdział 3). */
export const TRASH_DAYS = 30;

const byPosition = (a: BlockRecord, b: BlockRecord) =>
  a.position < b.position ? -1 : a.position > b.position ? 1 : a.id < b.id ? -1 : a.id > b.id ? 1 : 0;

/** Kolejność notatek: przypięte, potem od ostatnio edytowanych (api/README.md, rozdział 3). */
const byListOrder = (a: NoteRecord, b: NoteRecord) =>
  Number(b.pinned) - Number(a.pinned) || (a.editedAt < b.editedAt ? 1 : a.editedAt > b.editedAt ? -1 : 0);

/** Tytuł i podgląd na liście: własny tytuł albo pierwsza linijka. */
export function describeNote(ownTitle: string | null, blocks: { type: BlockType; text: string }[]): { title: string; preview: string } {
  const lines = blocks.map((b) => b.text.trim()).filter((t) => t.length > 0);
  const custom = ownTitle?.trim();
  if (custom) return { title: custom, preview: lines.slice(0, 2).join(' · ') };
  if (lines.length === 0) {
    // Notatka z samym zdjęciem/plikiem — tytuł zamiast „Bez tytułu”
    const images = blocks.filter((b) => b.type === 'image').length;
    const files = blocks.filter((b) => b.type === 'file').length;
    if (images > 0) lines.push(images === 1 ? 'Zdjęcie' : `Zdjęcia (${images})`);
    else if (files > 0) lines.push(files === 1 ? 'Plik' : `Pliki (${files})`);
  }
  return { title: lines[0] ?? '', preview: lines.slice(1, 3).join(' · ') };
}

/** Operacje na notatkach dla interfejsu. Każda zmiana zapisuje się lokalnie i trafia do outboxa (NotesRepository.kt). */
export class NotesRepo {
  constructor(
    private readonly store: LocalStore,
    private readonly inboxNotebookId: () => string | undefined,
    private readonly onChange: () => void,
    private readonly userId: () => string | undefined = () => undefined,
  ) {
    store.onBlocksChanged((noteId) => (noteId === null ? this.summaries.clear() : this.summaries.delete(noteId)));
  }

  /** Tytuły i podglądy notatek na liście (patrz `summary`). */
  private readonly summaries = new Map<string, { key: string; title: string; preview: string }>();

  private get db() {
    return this.store.db;
  }

  // ------------------------------------------------------------------ odczyt

  async blocks(noteId: string): Promise<BlockRecord[]> {
    const all = await this.db.blocks.where('[noteId+position]').between([noteId, ''], [noteId, '￿']).toArray();
    return all.filter((b) => !b.deleted).sort(byPosition);
  }

  async note(noteId: string): Promise<NoteRecord | undefined> {
    const n = await this.db.notes.get(noteId);
    return n && !n.deleted ? n : undefined;
  }

  // ------------------------------------------------------------------ notatniki

  /** Notatniki: Skrzynka pierwsza, potem alfabetycznie (api/README.md, rozdział 3). */
  async notebooks(): Promise<NotebookItem[]> {
    const me = this.userId();
    const members = (await this.db.members.toArray()).filter((m) => !m.deleted);
    const items = (await this.db.notebooks.toArray())
      .filter((n) => !n.deleted)
      .map((notebook): NotebookItem => {
        const inNotebook = members.filter((m) => m.notebookId === notebook.id);
        const mine = inNotebook.find((m) => m.userId === me)?.role;
        const role: Role = notebook.ownerId === me || notebook.kind === 'inbox' ? 'owner' : (mine ?? 'viewer');
        return {
          notebook, role, synced: notebook.version > 0,
          name: notebook.kind === 'inbox' ? 'Skrzynka' : notebook.name,
          shared: inNotebook.length > 1,
        };
      });
    return items.sort((a, b) =>
      Number(b.notebook.kind === 'inbox') - Number(a.notebook.kind === 'inbox') ||
      a.name.localeCompare(b.name, 'pl', { sensitivity: 'base' }));
  }

  /** Notatki udostępnione pojedynczo: komu i przez kogo. */
  private async noteSharing(noteId?: string): Promise<Map<string, NoteSharing>> {
    const me = this.userId();
    const out = new Map<string, NoteSharing>();
    const members = noteId ? this.db.noteMembers.where('noteId').equals(noteId) : this.db.noteMembers.toCollection();
    for (const m of await members.filter((m) => !m.deleted).toArray()) {
      const entry = out.get(m.noteId) ?? { ownerName: m.ownerName, people: [] };
      entry.people.push(m.displayName);
      if (m.userId === me) entry.mine = m.role;
      out.set(m.noteId, entry);
    }
    return out;
  }

  /** Co wolno mi zrobić z notatką; undefined — nie ma takiej notatki. */
  async noteAccess(noteId: string): Promise<NoteAccess | undefined> {
    const note = await this.note(noteId);
    if (!note) return undefined;
    const role = (await this.notebooks()).find((n) => n.notebook.id === note.notebookId)?.role;
    const sharing = (await this.noteSharing(noteId)).get(noteId);
    const manage = role === 'owner' || role === 'editor';
    return {
      edit: manage || sharing?.mine === 'editor', manage, share: role === 'owner', sharing,
      sharedWithMe: role === undefined && sharing?.mine !== undefined,
    };
  }

  async createNotebook(name: string, icon: string | null = null): Promise<string> {
    const id = uuidv7();
    // ownerId ustawia serwer (nie ma go w łatce) — lokalnie potrzebny od razu, żeby znać swoją rolę
    await this.store.create('notebook', { id, kind: 'regular', name: name.trim(), icon, ownerId: this.userId() });
    this.onChange();
    return id;
  }

  async renameNotebook(id: string, name: string): Promise<void> {
    await this.store.update('notebook', id, { name: name.trim() });
    this.onChange();
  }

  deleteNotebook(id: string, trashNotes = false): Promise<void> {
    return this.deleteNotebooks([id], trashNotes);
  }

  /**
   * Usuwa notatniki. Serwer pozwala usunąć tylko pusty notatnik, więc najpierw przenosimy ich notatki
   * (także te w koszu) do Skrzynki — w tej samej kolejce, przed usunięciem. `trashNotes` — notatki trafiają przy tym
   * do kosza; te, które już w nim były, zachowują swoją datę usunięcia.
   */
  async deleteNotebooks(ids: string[], trashNotes = false): Promise<void> {
    const inbox = this.inboxNotebookId();
    if (!inbox || ids.includes(inbox)) throw new Error('Skrzynki nie da się usunąć');
    await this.store.tx(async () => {
      const notes = await this.db.notes.where('notebookId').anyOf(ids).filter((n) => !n.deleted).toArray();
      const toTrash = trashNotes ? notes.filter((n) => n.trashedAt === null) : [];
      const toMove = trashNotes ? notes.filter((n) => n.trashedAt !== null) : notes;
      await this.store.updateNotes(toTrash.map((n) => n.id), { notebookId: inbox, trashedAt: this.store.now() });
      await this.store.updateNotes(toMove.map((n) => n.id), { notebookId: inbox });
      for (const id of ids) {
        const notebook = await this.db.notebooks.get(id);
        if (notebook?.version === 0) {
          // Nigdy nie trafił na serwer — wystarczy usunąć go lokalnie (razem z jego wpisem w kolejce)
          await this.store.delete('notebook', id);
        } else {
          // Osobny wpis na końcu kolejki: serwer usuwa tylko pusty notatnik (inaczej validation_failed)
          await this.store.update('notebook', id, { deleted: true }, true);
        }
      }
    });
    this.onChange();
  }

  /** Ile notatek (poza usuniętymi) jest w każdym z tych notatników — także w koszu. */
  async notebookNoteCounts(ids: string[]): Promise<Map<string, number>> {
    const counts = new Map(ids.map((id) => [id, 0]));
    await this.db.notes.where('notebookId').anyOf(ids).filter((n) => !n.deleted)
      .each((n) => { counts.set(n.notebookId, counts.get(n.notebookId)! + 1); });
    return counts;
  }

  async moveNote(noteId: string, notebookId: string): Promise<void> {
    // Notatnika nie ma jeszcze na serwerze: przeniesienie idzie osobnym wpisem, za jego utworzeniem. Doklejone do
    // wcześniejszej zmiany tej notatki dotarłoby przed notatnikiem i serwer by je odrzucił.
    const unsent = (await this.db.notebooks.get(notebookId))?.version === 0;
    await this.store.update('note', noteId, { notebookId }, unsent);
    this.onChange();
  }

  /** Tworzy notatnik i od razu przenosi do niego notatkę; zwraca id notatnika. */
  async moveToNewNotebook(noteId: string, name: string): Promise<string> {
    const id = await this.store.tx(async () => {
      const created = await this.createNotebook(name);
      await this.moveNote(noteId, created);
      return created;
    });
    this.onChange();
    return id;
  }

  // ------------------------------------------------------------------ lista

  /** Czy ktoś udostępnił mi pojedyncze notatki (widok „Udostępnione mi”). */
  async hasNotesSharedWithMe(): Promise<boolean> {
    const me = this.userId();
    if (!me) return false;
    const ids = (await this.db.noteMembers.where('userId').equals(me).filter((m) => !m.deleted).toArray()).map((m) => m.noteId);
    const notes = (await this.db.notes.bulkGet(ids)).filter((n) => n && !n.deleted && n.trashedAt === null);
    const known = new Set(await this.db.notebooks.toCollection().primaryKeys());
    return notes.some((n) => !known.has(n!.notebookId));
  }

  /**
   * Lista notatek z tytułem i podglądem; `query` — wyszukiwanie po prefiksach słów, bez polskich znaków.
   * Kosz: od ostatnio usuniętych.
   */
  async list(query: string, filter: NoteFilter = { kind: 'all' }): Promise<NoteListItem[]> {
    let notes: NoteRecord[];
    const q = words(query);
    const trash = filter.kind === 'trash';
    const notebooks = new Map((await this.notebooks()).map((n) => [n.notebook.id, n]));
    const sharing = await this.noteSharing();
    const sharedWithMe = (n: NoteRecord) => sharing.get(n.id)?.mine !== undefined && !notebooks.has(n.notebookId);
    const visible = (n: NoteRecord) =>
      !n.deleted && (trash ? n.trashedAt !== null && !sharedWithMe(n) : n.trashedAt === null) && // kosz to sprawa właściciela
      (filter.kind !== 'notebook' || n.notebookId === filter.id) &&
      (filter.kind !== 'shared' || sharedWithMe(n));
    if (q.length === 0) {
      notes = await this.db.notes.filter(visible).toArray();
    } else {
      let ids: Set<string> | undefined;
      for (const w of q) {
        const hits = new Set(
          (await this.db.search.where('words').startsWith(w).toArray()).map((s) => s.noteId),
        );
        ids = ids ? new Set([...ids].filter((id) => hits.has(id))) : hits;
        if (ids.size === 0) break;
      }
      notes = (await this.db.notes.bulkGet([...(ids ?? [])])).filter((n): n is NoteRecord => !!n && visible(n));
    }
    if (trash) notes.sort((a, b) => (a.trashedAt! < b.trashedAt! ? 1 : a.trashedAt! > b.trashedAt! ? -1 : 0));
    else notes.sort(byListOrder);
    const notebookOf = (note: NoteRecord) => {
      const nb = filter.kind === 'notebook' ? undefined : notebooks.get(note.notebookId);
      return nb && nb.notebook.kind !== 'inbox' ? { notebookName: nb.name, notebookShared: nb.shared } : {};
    };
    // Odczyt całej tabeli linii (tani `count`): lista na żywo (useLiveQuery) odświeża się po zmianie dowolnej linii,
    // także gdy podglądy biorą się z pamięci podręcznej
    await this.db.blocks.count();
    return Promise.all(notes.map(async (note) => {
      const { title, preview } = await this.summary(note);
      return { note, title, preview, ...notebookOf(note), sharing: sharing.get(note.id) };
    }));
  }

  /**
   * Tytuł i podgląd notatki na liście — z pamięci podręcznej, dopóki notatka i jej linie się nie zmienią
   * (przy tysiącach notatek czytanie wszystkich linii po każdej zmianie spowalniało pisanie).
   */
  private async summary(note: NoteRecord): Promise<{ title: string; preview: string }> {
    const key = `${note.editedAt}|${note.updatedAt}|${note.title ?? ''}`;
    const hit = this.summaries.get(note.id);
    if (hit?.key === key) return hit;
    const blocks = await this.blocks(note.id);
    const entry = { key, ...describeNote(note.title, blocks) };
    this.summaries.set(note.id, entry);
    return entry;
  }

  /** Tytuł jak na liście: własny, pierwsza linijka albo „Zdjęcie”; pusty, gdy notatka nie ma treści. */
  async noteTitle(note: NoteRecord): Promise<string> {
    return (await this.summary(note)).title;
  }

  // ------------------------------------------------------------------ zmiany

  /** Nowa notatka (domyślnie w Skrzynce); każda linia tekstu to osobny blok (skróty Markdown działają). */
  async createNote(text = '', id: string = uuidv7(), notebookId: string | undefined = this.inboxNotebookId()): Promise<string> {
    if (!notebookId) throw new Error('Brak zalogowanego użytkownika');
    await this.store.tx(async () => {
      await this.store.create('note', { id, notebookId, editedAt: this.store.now() });
      let position: string | null = null;
      const lines = text.replace(/\r\n?/g, '\n').trimEnd().split('\n');
      for (const line of lines) {
        position = keyBetween(position, null);
        const m = detectShortcut(line);
        await this.store.create('block', {
          id: uuidv7(), noteId: id, position, type: m?.type ?? 'paragraph', level: m?.level ?? null,
          text: m?.text ?? line, marks: [],
        });
      }
    });
    this.onChange();
    return id;
  }

  async updateBlock(noteId: string, blockId: string, patch: Patch): Promise<void> {
    await this.store.tx(async () => {
      await this.store.update('block', blockId, patch);
      await this.touch(noteId);
    });
    this.onChange();
  }

  updateText(noteId: string, blockId: string, text: string, marks: Mark[]): Promise<void> {
    return this.updateBlock(noteId, blockId, { text, marks });
  }

  /** Wstawia blok za `afterBlockId` (null = na początku notatki). */
  async insertBlockAfter(
    noteId: string,
    afterBlockId: string | null,
    fields: {
      id: string; type: BlockType; text: string; marks: Mark[]; level: number | null; indent: number;
      attachmentId?: string | null; checked?: boolean; groupId?: string | null;
    },
  ): Promise<void> {
    await this.store.tx(async () => {
      const blocks = await this.blocks(noteId);
      const index = blocks.findIndex((b) => b.id === afterBlockId);
      const before = index >= 0 ? blocks[index].position : null;
      const after = blocks[index + 1]?.position ?? null;
      // Remis pozycji (np. dwa urządzenia offline) — wstawiamy za poprzednim
      const position = before !== null && after !== null && before >= after
        ? keyBetween(before, null)
        : keyBetween(before, after);
      await this.store.create('block', { ...fields, noteId, position });
      await this.touch(noteId);
    });
    this.onChange();
  }

  /** Nowy załącznik (zdjęcie albo plik) jako blok za `afterBlockId`. Plik musi być już zaimportowany (importFile). */
  async addAttachment(
    noteId: string, afterBlockId: string | null, file: ImportedFile, blockId: string = uuidv7(),
    attachmentId: string = uuidv7(),
  ) {
    await this.store.tx(async () => {
      await this.store.create('attachment', {
        id: attachmentId, noteId, sha256: file.sha256, mimeType: file.mimeType, fileName: file.fileName,
        size: file.size, width: file.width, height: file.height, thumbnailSha256: file.thumbnailSha256,
      });
      await this.insertBlockAfter(noteId, afterBlockId, {
        id: blockId, type: file.isImage ? 'image' : 'file', text: '', marks: [], level: null, indent: 0, attachmentId,
      });
    });
    this.onChange();
  }

  /** Usuwa blok zdjęcia/pliku razem z rekordem załącznika (bajty serwer usunie sam, gdy nikt ich nie używa). */
  async deleteAttachmentBlock(noteId: string, blockId: string): Promise<void> {
    await this.store.tx(async () => {
      const block = await this.db.blocks.get(blockId);
      await this.updateBlock(noteId, blockId, { deleted: true });
      if (block?.attachmentId) await this.store.update('attachment', block.attachmentId, { deleted: true });
    });
    this.onChange();
  }

  async attachment(id: string): Promise<AttachmentRecord | undefined> {
    const a = await this.db.attachments.get(id);
    return a && !a.deleted ? a : undefined;
  }

  /** Przenosi blok za `afterBlockId` (null = na początek notatki) — nowa pozycja między sąsiadami. */
  async moveBlock(noteId: string, blockId: string, afterBlockId: string | null): Promise<void> {
    await this.store.tx(async () => {
      const blocks = (await this.blocks(noteId)).filter((b) => b.id !== blockId);
      const index = afterBlockId === null ? -1 : blocks.findIndex((b) => b.id === afterBlockId);
      if (afterBlockId !== null && index < 0) return;
      const before = index >= 0 ? blocks[index].position : null;
      const after = blocks[index + 1]?.position ?? null;
      const position = before !== null && after !== null && before >= after ? keyBetween(before, null) : keyBetween(before, after);
      await this.updateBlock(noteId, blockId, { position });
    });
  }

  async deleteBlock(noteId: string, blockId: string): Promise<void> {
    await this.updateBlock(noteId, blockId, { deleted: true });
  }

  /** Własny tytuł notatki; pusty = znowu pierwsza linijka (null w kontrakcie). */
  async setTitle(noteId: string, title: string | null): Promise<void> {
    const value = title?.replace(/\s+/g, ' ').trim().slice(0, 200) || null;
    await this.store.tx(async () => {
      const before = await this.db.notes.get(noteId);
      if (!before || (before.title ?? null) === value) return;
      await this.store.update('note', noteId, { title: value });
      await this.touch(noteId);
    });
    this.onChange();
  }

  async setPinned(noteId: string, pinned: boolean): Promise<void> {
    await this.store.update('note', noteId, { pinned });
    this.onChange();
  }

  async moveToTrash(noteId: string): Promise<void> {
    await this.store.update('note', noteId, { trashedAt: this.store.now() });
    this.onChange();
  }

  /** Wiele notatek naraz do kosza; pomija te, których nie wolno mi zmieniać (cudzy notatnik tylko do czytania). */
  async moveManyToTrash(noteIds: string[]): Promise<number> {
    const editable = await this.editableNotebooks();
    const notes = (await this.db.notes.bulkGet(noteIds))
      .filter((n): n is NoteRecord => !!n && !n.deleted && n.trashedAt === null && editable.has(n.notebookId));
    if (notes.length === 0) return 0;
    await this.store.updateNotes(notes.map((n) => n.id), { trashedAt: this.store.now() });
    this.onChange();
    return notes.length;
  }

  private async editableNotebooks(): Promise<Set<string>> {
    const editable = new Set((await this.notebooks()).filter((n) => n.role !== 'viewer').map((n) => n.notebook.id));
    const inbox = this.inboxNotebookId();
    if (inbox) editable.add(inbox); // Skrzynka jest zawsze moja — także zanim jej rekord dotrze z serwera
    return editable;
  }

  async restoreFromTrash(noteId: string): Promise<void> {
    await this.store.update('note', noteId, { trashedAt: null });
    this.onChange();
  }

  /** Trwałe usunięcie — tylko notatki z kosza (serwer usuwa też jej bloki i załączniki). */
  async deleteForever(noteId: string): Promise<void> {
    const note = await this.db.notes.get(noteId);
    if (!note || note.trashedAt === null) return;
    await this.store.update('note', noteId, { deleted: true });
    this.onChange();
  }

  /** Opróżnia kosz (notatki, które wolno mi zmieniać); `olderThanDays` — tylko starsze niż tyle dni. */
  async emptyTrash(olderThanDays?: number): Promise<number> {
    const limit = olderThanDays === undefined ? null : new Date(Date.now() - olderThanDays * 86_400_000).toISOString();
    const editable = await this.editableNotebooks();
    const old = await this.db.notes
      .filter((n) => !n.deleted && n.trashedAt !== null && editable.has(n.notebookId) && (limit === null || n.trashedAt < limit))
      .toArray();
    if (old.length === 0) return 0;
    await this.store.updateNotes(old.map((n) => n.id), { deleted: true });
    this.onChange();
    return old.length;
  }

  /**
   * Pusta notatka utworzona przed chwilą (ktoś kliknął „Nowa notatka” i się rozmyślił) znika:
   * niewysłana — bez śladu, już wysłana — do kosza (trwale usunąć można tylko notatkę z kosza).
   */
  async discardIfEmpty(noteId: string): Promise<boolean> {
    const note = await this.db.notes.get(noteId);
    if (!note || note.deleted || note.trashedAt !== null) return false;
    if ((await this.blocks(noteId)).some((b) => b.text.trim().length > 0 || ['divider', 'image', 'file'].includes(b.type))) return false;
    if (note.version === 0) await this.store.deleteNoteLocally(noteId);
    else await this.moveToTrash(noteId);
    return true;
  }

  // ------------------------------------------------------------------ import

  /**
   * Paczka zaimportowanych notatek jednym zapisem zbiorczym (LocalStore.createMany): notatki z oryginalnymi datami,
   * linie, załączniki (pliki muszą być już zapisane — importFile) i tagi (istniejące o tej samej nazwie są używane
   * ponownie). Nie uruchamia synchronizacji — po całym imporcie wywołaj `changed()`.
   */
  async importNotes(notes: ImportedNote[]): Promise<string[]> {
    const me = this.userId();
    const ids: string[] = [];
    await this.store.tx(async () => {
      const now = this.store.now();
      const items: Parameters<LocalStore['createMany']>[0] = [];
      const tags = (await this.db.tags.toArray()).filter((t) => !t.deleted).map((t) => ({ id: t.id, name: t.name }));
      for (const input of notes) {
        const id = uuidv7();
        ids.push(id);
        const createdAt = input.createdAt ?? now;
        items.push({
          entity: 'note',
          fields: { id, notebookId: input.notebookId, title: input.title, pinned: input.pinned ?? false, createdAt, editedAt: input.editedAt ?? createdAt },
        });
        let position: string | null = null;
        const lines: ImportedBlock[] = input.blocks.length > 0 ? input.blocks : [{ type: 'paragraph', text: '', marks: [], level: null, indent: 0, checked: false }];
        const lineIds = lines.map(() => uuidv7());
        const groups = new Map<number, string>();
        for (const [i, b] of lines.entries()) {
          position = keyBetween(position, null);
          let groupId: string | null = null;
          if (b.group !== undefined) {
            if (!groups.has(b.group)) groups.set(b.group, uuidv7());
            groupId = groups.get(b.group)!;
          }
          let attachmentId: string | null = null;
          if (b.file) {
            attachmentId = uuidv7();
            const f = b.file;
            items.push({
              entity: 'attachment',
              fields: {
                id: attachmentId, noteId: id, sha256: f.sha256, mimeType: f.mimeType, fileName: f.fileName, size: f.size,
                width: f.width, height: f.height, thumbnailSha256: f.thumbnailSha256, createdAt,
              },
            });
          }
          items.push({
            entity: 'block',
            fields: {
              id: lineIds[i], noteId: id, position, createdAt,
              type: b.file ? (b.file.isImage ? 'image' : 'file') : b.type,
              text: b.text, marks: b.marks, level: b.level, indent: b.indent, checked: b.checked, attachmentId,
              language: b.language ?? null, groupId, conflictOf: (b.conflictOf !== undefined && lineIds[b.conflictOf]) || null,
            },
          });
        }
        for (const name of new Set(input.tags.map((t) => t.trim().slice(0, 100)).filter((t) => t))) {
          let tag = tags.find((t) => t.name.localeCompare(name, 'pl', { sensitivity: 'accent' }) === 0);
          if (!tag) {
            // ownerId ustawia serwer — lokalnie potrzebny od razu (jak przy notatniku)
            tag = { id: uuidv7(), name };
            tags.push(tag);
            items.push({ entity: 'tag', fields: { id: tag.id, ownerId: me, name, createdAt: now } });
          }
          items.push({ entity: 'noteTag', fields: { id: noteTagId(id, tag.id), ownerId: me, noteId: id, tagId: tag.id, createdAt: now } });
        }
      }
      await this.store.createMany(items);
    });
    return ids;
  }

  /** Daje znać, że dane się zmieniły (uruchamia synchronizację) — np. po zakończeniu importu. */
  changed(): void {
    this.onChange();
  }

  private async touch(noteId: string) {
    await this.store.update('note', noteId, { editedAt: this.store.now() });
  }
}

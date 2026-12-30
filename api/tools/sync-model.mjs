// Implementacja referencyjna reguł `POST /sync/push` (api/README.md, rozdział 6.1).
// Służy tylko do generowania i sprawdzania fixtures/sync/*.json — nie jest kodem produkcyjnym.
import { keyBetween } from './fractional-index.mjs';
import { conflictCopyId, nameUuid, noteTagId } from './derived-ids.mjs';

// Kolejność pól w rekordach (tak jak w openapi.yaml).
export const ENTITY_FIELDS = {
  notebook: ['kind', 'name', 'icon', 'ownerId'],
  notebookMember: ['notebookId', 'userId', 'role', 'displayName'],
  note: ['notebookId', 'title', 'pinned', 'trashedAt', 'editedAt'],
  block: ['noteId', 'position', 'type', 'text', 'marks', 'level', 'indent', 'checked', 'language',
    'attachmentId', 'conflictOf', 'groupId', 'contentVersion'],
  tag: ['ownerId', 'name'],
  noteTag: ['ownerId', 'noteId', 'tagId'],
  attachment: ['noteId', 'sha256', 'mimeType', 'fileName', 'size', 'width', 'height', 'thumbnailSha256'],
  noteMember: ['noteId', 'userId', 'role', 'displayName', 'ownerName'],
};
const META_FIELDS = ['version', 'seq', 'createdAt', 'createdBy', 'updatedAt', 'updatedBy', 'deleted'];

// Pola dozwolone w łatkach (schematy *Patch w openapi.yaml).
const PATCH_FIELDS = {
  notebook: ['name', 'icon', 'createdAt', 'deleted'],
  note: ['notebookId', 'title', 'pinned', 'trashedAt', 'editedAt', 'createdAt', 'deleted'],
  block: ['noteId', 'position', 'type', 'text', 'marks', 'level', 'indent', 'checked', 'language',
    'attachmentId', 'conflictOf', 'groupId', 'createdAt', 'deleted'],
  tag: ['name', 'createdAt', 'deleted'],
  noteTag: ['noteId', 'tagId', 'createdAt', 'deleted'],
  attachment: ['noteId', 'sha256', 'mimeType', 'fileName', 'size', 'width', 'height', 'thumbnailSha256',
    'createdAt', 'deleted'],
};

// Pola niezmienne po utworzeniu (oprócz createdAt, niezmiennego wszędzie).
const IMMUTABLE = {
  notebook: [],
  note: [],
  block: ['noteId'],
  tag: [],
  noteTag: ['noteId', 'tagId'],
  attachment: ['noteId', 'sha256', 'mimeType', 'fileName', 'size', 'width', 'height', 'thumbnailSha256'],
};

// Pola notatki, które może zmieniać osoba z dostępem tylko do niej (rola „editor”). Notatnik, kosz i przypięcie są właściciela.
const SHARED_NOTE_FIELDS = ['title', 'editedAt'];

const CONTENT_FIELDS = ['text', 'marks'];

/** Formatowanie z wartością i dozwolone wartości (api/README.md, rozdział 4). */
const MARK_VALUES = {
  color: ['red', 'orange', 'yellow', 'green', 'blue', 'purple', 'gray'],
  font: ['serif', 'mono', 'hand'],
  size: ['small', 'large', 'huge'],
};
const MARK_TYPES = ['bold', 'italic', 'underline', 'strike', 'code', 'highlight', 'link', ...Object.keys(MARK_VALUES)];

function validMarks(marks) {
  return Array.isArray(marks) && marks.every((m) =>
    MARK_TYPES.includes(m.type) &&
    (MARK_VALUES[m.type] ? MARK_VALUES[m.type].includes(m.value) : m.value == null));
}

const DEFAULTS = {
  notebook: { name: null, icon: null },
  note: { notebookId: null, title: null, pinned: false, trashedAt: null },
  block: {
    noteId: null, position: null, type: 'paragraph', text: '', marks: [], level: null, indent: 0,
    checked: false, language: null, attachmentId: null, conflictOf: null, groupId: null,
  },
  tag: { name: null },
  noteTag: { noteId: null, tagId: null },
  attachment: {
    noteId: null, sha256: null, mimeType: null, fileName: null, size: null, width: null, height: null,
    thumbnailSha256: null,
  },
};

const REQUIRED_ON_CREATE = {
  notebook: ['name'],
  note: ['notebookId'],
  block: ['noteId', 'position'],
  tag: ['name'],
  noteTag: ['noteId', 'tagId'],
  attachment: ['noteId', 'sha256', 'mimeType', 'fileName', 'size'],
};

export const notebookMemberId = (notebookId, userId) =>
  nameUuid(`notebook-member:${notebookId.toLowerCase()}:${userId.toLowerCase()}`);

export const noteMemberId = (noteId, userId) => nameUuid(`note-member:${noteId.toLowerCase()}:${userId.toLowerCase()}`);

const clone = (x) => structuredClone(x);
const deepEqual = (a, b) => JSON.stringify(a) === JSON.stringify(b);
const key = (entity, id) => `${entity}:${id}`;

/** Buduje rekord z polami w ustalonej kolejności. */
export function makeRecord(entity, fields) {
  const r = { id: fields.id, entity };
  for (const f of [...ENTITY_FIELDS[entity], ...META_FIELDS]) r[f] = fields[f] ?? null;
  return r;
}

export class SyncServer {
  constructor({ now, seq, records, users = {} }) {
    this.now = now;
    this.seq = seq;
    this.users = users; // userId -> displayName
    this.records = new Map();
    for (const r of records) this.records.set(key(r.entity, r.id), clone(r));
    this.processed = new Map();
    this.revocations = []; // { seq, userId, entity, id } — rekordy, do których użytkownik stracił dostęp
  }

  get(entity, id) {
    return id == null ? undefined : this.records.get(key(entity, id));
  }

  allRecords() {
    return [...this.records.values()]
      .sort((a, b) => (a.entity < b.entity ? -1 : a.entity > b.entity ? 1 : a.id < b.id ? -1 : a.id > b.id ? 1 : 0))
      .map(clone);
  }

  // ------------------------------------------------------------------ uprawnienia
  role(userId, notebookId) {
    for (const r of this.records.values()) {
      if (r.entity === 'notebookMember' && !r.deleted && r.notebookId === notebookId && r.userId === userId) {
        return r.role;
      }
    }
    return null;
  }

  /** Notatnik, od którego rekord dziedziczy uprawnienia; null = rekord prywatny (ownerId). */
  notebookOf(entity, rec) {
    switch (entity) {
      case 'notebook': return rec.id;
      case 'notebookMember': return rec.notebookId;
      case 'note': return rec.notebookId;
      case 'block':
      case 'attachment':
      case 'noteMember': return this.get('note', rec.noteId)?.notebookId ?? undefined;
      default: return null;
    }
  }

  /** Rola nadana na pojedynczą notatkę (rekord noteMember). */
  noteRole(userId, noteId) {
    for (const r of this.records.values()) {
      if (r.entity === 'noteMember' && !r.deleted && r.noteId === noteId && r.userId === userId) return r.role;
    }
    return null;
  }

  canRead(userId, entity, rec) {
    const nb = this.notebookOf(entity, rec);
    if (nb === null) return rec.ownerId === userId;
    if (['note', 'block', 'attachment'].includes(entity) && this.noteRole(userId, rec.noteId ?? rec.id) !== null) return true;
    return nb !== undefined && this.role(userId, nb) !== null;
  }

  canEditIn(userId, notebookId) {
    const role = this.role(userId, notebookId);
    return role === 'owner' || role === 'editor';
  }

  /** Pisanie w notatce: przez rolę w notatniku albo na samą notatkę. */
  canEditNote(userId, note) {
    return this.canEditIn(userId, note.notebookId) || this.noteRole(userId, note.id) === 'editor';
  }

  // ------------------------------------------------------------------ zapis
  nextSeq() {
    this.seq += 1;
    return this.seq;
  }

  touch(rec, userId) {
    rec.version += 1;
    rec.seq = this.nextSeq();
    rec.updatedAt = this.now;
    rec.updatedBy = userId;
  }

  insert(entity, fields, userId, createdAt) {
    const rec = makeRecord(entity, {
      ...fields,
      version: 1,
      seq: this.nextSeq(),
      createdAt: createdAt ?? this.now,
      createdBy: userId,
      updatedAt: this.now,
      updatedBy: userId,
      deleted: false,
      ...(entity === 'block' ? { contentVersion: 1 } : {}),
    });
    this.records.set(key(entity, rec.id), rec);
    return rec;
  }

  members(notebookId) {
    const out = new Set();
    for (const r of this.records.values()) {
      if (r.entity === 'notebookMember' && !r.deleted && r.notebookId === notebookId) out.add(r.userId);
    }
    return out;
  }

  /**
   * Po przeniesieniu notatki: bloki i załączniki dostają nowy seq (bez zmiany wersji), żeby członkowie
   * nowego notatnika je pobrali; członkowie starego notatnika bez dostępu do nowego dostają revocations.
   */
  afterNoteMove(note, oldNotebookId) {
    const children = [...this.records.values()]
      .filter((r) => ['block', 'attachment', 'noteMember'].includes(r.entity) && !r.deleted && r.noteId === note.id)
      .sort((a, b) => (a.entity + a.id < b.entity + b.id ? -1 : 1));
    for (const c of children) c.seq = this.nextSeq();
    // Osoby z dostępem do samej notatki zachowują go bez względu na notatnik
    const keep = new Set([...this.members(note.notebookId), ...children.filter((c) => c.entity === 'noteMember').map((c) => c.userId)]);
    const lost = [...this.members(oldNotebookId)].filter((u) => !keep.has(u)).sort();
    for (const userId of lost) {
      for (const r of [note, ...children.filter((c) => c.entity !== 'noteMember')]) {
        this.revocations.push({ seq: this.nextSeq(), userId, entity: r.entity, id: r.id });
      }
    }
  }

  /** Trwałe usunięcie z kaskadą: notatka -> bloki, załączniki, noteTag, noteMember; tag -> noteTag; notatnik -> członkostwa. */
  markDeleted(entity, rec, userId) {
    rec.deleted = true;
    this.touch(rec, userId);
    const children = [];
    for (const r of this.records.values()) {
      if (r.deleted) continue;
      if (entity === 'note' && ['block', 'attachment', 'noteTag', 'noteMember'].includes(r.entity) && r.noteId === rec.id) children.push(r);
      if (entity === 'tag' && r.entity === 'noteTag' && r.tagId === rec.id) children.push(r);
      if (entity === 'notebook' && r.entity === 'notebookMember' && r.notebookId === rec.id) children.push(r);
    }
    children.sort((a, b) => (a.entity + a.id < b.entity + b.id ? -1 : 1));
    for (const c of children) {
      c.deleted = true;
      this.touch(c, userId);
    }
  }

  // ------------------------------------------------------------------ push
  push(userId, changes) {
    const results = [];
    for (const change of changes) {
      if (this.processed.has(change.opId)) {
        results.push(clone(this.processed.get(change.opId)));
        continue;
      }
      const result = this.applyOne(userId, change);
      this.processed.set(change.opId, clone(result));
      results.push(result);
    }
    return { results };
  }

  /** Wynik zmiany; puste pola są pomijane (PushResult w openapi.yaml). */
  result(opId, status, reason, record, conflictCopy = null) {
    const r = { opId, status };
    if (reason) r.reason = reason;
    if (record) r.record = clone(record);
    if (conflictCopy) r.conflictCopy = clone(conflictCopy);
    return r;
  }

  applyOne(userId, change) {
    const { opId, entity, id, baseVersion } = change;
    const patch = change.patch ?? {};
    const rec = this.get(entity, id);
    const ok = (r, copy) => this.result(opId, copy ? 'conflict' : 'applied', null, r, copy);
    const reject = (reason, r = null) =>
      this.result(opId, 'rejected', reason, r && this.canRead(userId, entity, r) ? r : null);

    if (!PATCH_FIELDS[entity]) return reject('validation_failed');
    if (Object.keys(patch).some((f) => !PATCH_FIELDS[entity].includes(f))) return reject('validation_failed', rec);
    // Wartości pól — tu tylko te, których dotyczą scenariusze (pełna walidacja: PatchValidator na serwerze)
    if ('title' in patch && patch.title !== null && (typeof patch.title !== 'string' || patch.title.length > 200)) {
      return reject('validation_failed', rec);
    }
    if ('marks' in patch && !validMarks(patch.marks)) return reject('validation_failed', rec);

    // Reguły 2–3: rekord nie istnieje
    if (!rec) {
      if (baseVersion !== 0) return reject('not_found');
      return this.create(userId, change, reject, ok);
    }

    // Reguła 4: uprawnienia i stan rodzica
    const denied = this.checkWrite(userId, entity, rec, patch);
    if (denied) return reject(denied, rec);

    // Reguła 5
    if (baseVersion > rec.version) return reject('invalid_base_version', rec);

    // Reguła 6
    for (const f of ['createdAt', ...IMMUTABLE[entity]]) {
      if (f in patch && !deepEqual(patch[f], rec[f])) return reject('immutable_field', rec);
    }

    const stale = baseVersion < rec.version;
    const contentDiffers = entity === 'block' && CONTENT_FIELDS.some((f) => f in patch && !deepEqual(patch[f], rec[f]));
    const contentChangedSinceBase = entity === 'block' && rec.contentVersion > baseVersion;

    // Reguły 7–9: usunięcie
    if (patch.deleted === true) {
      if (rec.deleted) return ok(rec);
      if (stale && contentChangedSinceBase) return reject('modified_since_base', rec);
      // Klient scala niewysłane zmiany: „do kosza” i „usuń na zawsze” mogą przyjść w jednej łatce
      const trashedHere = (patch.trashedAt ?? null) !== null && !stale;
      if (entity === 'note' && rec.trashedAt === null && !trashedHere) {
        return reject(stale ? 'modified_since_base' : 'validation_failed', rec);
      }
      if (entity === 'notebook' && this.hasLiveNotes(rec.id)) return reject('validation_failed', rec);
      this.markDeleted(entity, rec, userId);
      return ok(rec);
    }

    // Reguły 10–11: rekord usunięty
    if (rec.deleted) {
      if (!contentDiffers) return reject('deleted', rec);
      this.applyFields(rec, { ...patch, deleted: false }, userId, true);
      return ok(rec);
    }

    // Reguła 12: konflikt treści
    if (stale && contentDiffers && contentChangedSinceBase) {
      const nonContent = Object.fromEntries(Object.entries(patch).filter(([f]) => !CONTENT_FIELDS.includes(f)));
      this.applyFields(rec, nonContent, userId, false);
      const copy = this.insertConflictCopy(userId, opId, rec, patch);
      return ok(rec, copy);
    }

    // Reguła 13: ostatni zapis wygrywa
    const oldNotebook = rec.notebookId;
    this.applyFields(rec, patch, userId, contentDiffers);
    if (entity === 'note' && rec.notebookId !== oldNotebook) this.afterNoteMove(rec, oldNotebook);
    return ok(rec);
  }

  create(userId, change, reject, ok) {
    const { entity, id } = change;
    const patch = { ...change.patch };
    if (patch.deleted) return reject('not_found');
    delete patch.deleted;
    for (const f of REQUIRED_ON_CREATE[entity]) if (patch[f] == null) return reject('validation_failed');
    const createdAt = patch.createdAt;
    delete patch.createdAt;
    const fields = { ...DEFAULTS[entity], ...patch, id };

    switch (entity) {
      case 'notebook': {
        const rec = this.insert('notebook', { ...fields, kind: 'regular', ownerId: userId }, userId, createdAt);
        this.insert('notebookMember', {
          id: notebookMemberId(id, userId), notebookId: id, userId, role: 'owner',
          displayName: this.users[userId] ?? '',
        }, userId, createdAt);
        return ok(rec);
      }
      case 'note': {
        const nb = this.get('notebook', fields.notebookId);
        if (!nb) return reject('parent_not_found');
        if (nb.deleted) return reject('parent_deleted');
        if (!this.canEditIn(userId, nb.id)) return reject('forbidden');
        return ok(this.insert('note', { ...fields, editedAt: fields.editedAt ?? createdAt ?? this.now }, userId, createdAt));
      }
      case 'block':
      case 'attachment': {
        const note = this.get('note', fields.noteId);
        if (!note) return reject('parent_not_found');
        if (note.deleted) return reject('parent_deleted');
        if (!this.canEditNote(userId, note)) return reject('forbidden');
        return ok(this.insert(entity, fields, userId, createdAt));
      }
      case 'tag':
        return ok(this.insert('tag', { ...fields, ownerId: userId }, userId, createdAt));
      case 'noteTag': {
        if (id !== noteTagId(fields.noteId, fields.tagId)) return reject('validation_failed');
        const note = this.get('note', fields.noteId);
        const tag = this.get('tag', fields.tagId);
        if (!note || !tag) return reject('parent_not_found');
        if (note.deleted || tag.deleted) return reject('parent_deleted');
        if (!this.canRead(userId, 'note', note) || tag.ownerId !== userId) return reject('forbidden');
        return ok(this.insert('noteTag', { ...fields, ownerId: userId }, userId, createdAt));
      }
      default:
        return reject('validation_failed');
    }
  }

  /** Zwraca powód odrzucenia albo null. */
  checkWrite(userId, entity, rec, patch) {
    switch (entity) {
      case 'notebook':
        if (this.role(userId, rec.id) !== 'owner') return 'forbidden';
        if (rec.kind === 'inbox' && patch.deleted === true) return 'forbidden';
        return null;
      case 'note': {
        if (!this.canEditIn(userId, rec.notebookId)) {
          const allowed = this.noteRole(userId, rec.id) === 'editor' && Object.keys(patch).every((f) => SHARED_NOTE_FIELDS.includes(f));
          return allowed ? null : 'forbidden';
        }
        if ('notebookId' in patch && patch.notebookId !== rec.notebookId) {
          const target = this.get('notebook', patch.notebookId);
          if (!target) return 'parent_not_found';
          if (target.deleted) return 'parent_deleted';
          if (!this.canEditIn(userId, target.id)) return 'forbidden';
        }
        return null;
      }
      case 'block':
      case 'attachment': {
        const note = this.get('note', rec.noteId);
        if (!note || !this.canEditNote(userId, note)) return 'forbidden';
        if (note.deleted) return 'parent_deleted';
        return null;
      }
      case 'tag':
      case 'noteTag':
        return rec.ownerId === userId ? null : 'forbidden';
      default:
        return 'validation_failed';
    }
  }

  hasLiveNotes(notebookId) {
    for (const r of this.records.values()) {
      if (r.entity === 'note' && !r.deleted && r.notebookId === notebookId) return true;
    }
    return false;
  }

  /** Nadpisuje pola, które się różnią; bez różnic — bez nowej wersji. */
  applyFields(rec, patch, userId, contentChanged) {
    let changed = false;
    for (const [f, v] of Object.entries(patch)) {
      if (f === 'createdAt') continue;
      if (!deepEqual(rec[f], v)) {
        rec[f] = clone(v);
        changed = true;
      }
    }
    if (!changed) return;
    this.touch(rec, userId);
    if (contentChanged) rec.contentVersion = rec.version;
  }

  insertConflictCopy(userId, opId, rec, patch) {
    let next = null;
    for (const r of this.records.values()) {
      if (r.entity !== 'block' || r.deleted || r.noteId !== rec.noteId) continue;
      if (r.position > rec.position && (next === null || r.position < next.position)) next = r;
    }
    const fields = {};
    for (const f of ENTITY_FIELDS.block) if (f !== 'contentVersion') fields[f] = clone(rec[f]);
    for (const [f, v] of Object.entries(patch)) if (f !== 'createdAt' && f !== 'deleted') fields[f] = clone(v);
    fields.id = conflictCopyId(opId);
    fields.position = keyBetween(rec.position, next ? next.position : null);
    fields.conflictOf = rec.id;
    return this.insert('block', fields, userId, this.now);
  }
}

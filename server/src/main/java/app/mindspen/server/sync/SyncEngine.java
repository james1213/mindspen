package app.mindspen.server.sync;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import static app.mindspen.server.sync.EntityType.ATTACHMENT;
import static app.mindspen.server.sync.EntityType.BLOCK;
import static app.mindspen.server.sync.EntityType.NOTE;
import static app.mindspen.server.sync.EntityType.NOTEBOOK;
import static app.mindspen.server.sync.EntityType.NOTEBOOK_MEMBER;
import static app.mindspen.server.sync.EntityType.NOTE_MEMBER;
import static app.mindspen.server.sync.EntityType.NOTE_TAG;
import static app.mindspen.server.sync.EntityType.TAG;
import static app.mindspen.server.sync.Json.F;
import static app.mindspen.server.sync.Json.field;
import static app.mindspen.server.sync.Json.same;

/**
 * Reguły synchronizacji z api/README.md, rozdział 6.1 — port api/tools/sync-model.mjs.
 * Zgodność sprawdzają testy na api/fixtures/sync/*.json.
 * Wywołujący odpowiada za transakcję; silnik sam zakłada blokadę zapisu.
 */
public final class SyncEngine {

    private static final List<String> CONTENT_FIELDS = List.of("text", "marks");
    /** Pola notatki, które może zmieniać osoba z dostępem tylko do niej. Notatnik, kosz i przypięcie są właściciela. */
    private static final Set<String> SHARED_NOTE_FIELDS = Set.of("title", "editedAt");
    private static final Comparator<StoredRecord> BY_ENTITY_AND_ID =
            Comparator.comparing(r -> r.entity.json + r.id);

    private final RecordStore store;
    private final Clock clock;

    public SyncEngine(RecordStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    public record Change(UUID opId, String entity, UUID id, long baseVersion, ObjectNode patch) {
    }

    // =============================================================================== push

    public ArrayNode push(UUID userId, List<Change> changes) {
        store.lockForWrite();
        Instant now = now();
        ArrayNode results = F.arrayNode();
        for (Change change : changes) {
            Optional<RecordStore.ProcessedOp> processed = store.processed(change.opId());
            if (processed.isPresent()) {
                results.add(processed.get().userId().equals(userId)
                        ? processed.get().result()
                        : result(change.opId(), "rejected", "validation_failed", null, null));
                continue;
            }
            ObjectNode result = applyOne(userId, change, now);
            store.saveProcessed(change.opId(), userId, result, now);
            results.add(result);
        }
        return results;
    }

    private ObjectNode applyOne(UUID userId, Change change, Instant now) {
        Optional<EntityType> type = EntityType.fromJson(change.entity());
        if (type.isEmpty() || type.get().patchFields == null || change.patch() == null) {
            return result(change.opId(), "rejected", "validation_failed", null, null);
        }
        EntityType entity = type.get();
        ObjectNode patch = change.patch().deepCopy();
        StoredRecord rec = store.find(entity, change.id()).orElse(null);
        Outcome out = new Outcome(change.opId(), userId);

        for (String f : Json.names(patch)) {
            if (!entity.patchFields.contains(f)) return out.reject("validation_failed", rec);
        }
        if (PatchValidator.validate(entity, patch) != null) return out.reject("validation_failed", rec);

        // Reguły 2–3: rekord nie istnieje
        if (rec == null) {
            if (change.baseVersion() != 0) return out.reject("not_found", null);
            return create(userId, change.id(), entity, patch, out, now);
        }

        // Reguła 4: uprawnienia i stan rodzica
        String denied = checkWrite(userId, rec, patch);
        if (denied != null) return out.reject(denied, rec);

        // Reguła 5
        long base = change.baseVersion();
        if (base > rec.version) return out.reject("invalid_base_version", rec);

        // Reguła 6
        if (patch.has("createdAt") && !StoredRecord.parseInstant(patch.get("createdAt").asString()).equals(rec.createdAt)) {
            return out.reject("immutable_field", rec);
        }
        for (String f : entity.immutable) {
            if (patch.has(f) && !same(patch.get(f), field(rec.data, f))) return out.reject("immutable_field", rec);
        }

        boolean stale = base < rec.version;
        boolean contentDiffers = entity == BLOCK
                && CONTENT_FIELDS.stream().anyMatch(f -> patch.has(f) && !same(patch.get(f), field(rec.data, f)));
        boolean contentChangedSinceBase = entity == BLOCK && rec.contentVersion > base;

        // Reguły 7–9: usunięcie
        if (Json.isTrue(patch, "deleted")) {
            if (rec.deleted) return out.ok(rec);
            if (stale && contentChangedSinceBase) return out.reject("modified_since_base", rec);
            // Klient scala niewysłane zmiany: „do kosza” i „usuń na zawsze” mogą przyjść w jednej łatce
            boolean trashedHere = !stale && !field(patch, "trashedAt").isNull();
            if (entity == NOTE && rec.isNull("trashedAt") && !trashedHere) {
                return out.reject(stale ? "modified_since_base" : "validation_failed", rec);
            }
            if (entity == NOTEBOOK && store.hasLiveNotes(rec.id)) return out.reject("validation_failed", rec);
            markDeleted(rec, userId, now);
            return out.ok(rec);
        }

        // Reguły 10–11: rekord usunięty
        if (rec.deleted) {
            if (!contentDiffers) return out.reject("deleted", rec);
            ObjectNode restore = patch.deepCopy();
            restore.put("deleted", false);
            applyFields(rec, restore, userId, true, now);
            return out.ok(rec);
        }

        // Reguła 12: konflikt treści
        if (stale && contentDiffers && contentChangedSinceBase) {
            ObjectNode nonContent = patch.deepCopy();
            CONTENT_FIELDS.forEach(nonContent::remove);
            applyFields(rec, nonContent, userId, false, now);
            StoredRecord copy = insertConflictCopy(userId, change.opId(), rec, patch, now);
            return out.conflict(rec, copy);
        }

        // Reguła 13: ostatni zapis wygrywa
        UUID oldNotebook = entity == NOTE ? rec.uuid("notebookId") : null;
        applyFields(rec, patch, userId, contentDiffers, now);
        if (entity == NOTE && !Objects.equals(rec.uuid("notebookId"), oldNotebook)) afterNoteMove(rec, oldNotebook);
        return out.ok(rec);
    }

    private ObjectNode create(UUID userId, UUID id, EntityType entity, ObjectNode patch, Outcome out, Instant now) {
        if (Json.isTrue(patch, "deleted")) return out.reject("not_found", null);
        patch.remove("deleted");
        for (String f : entity.requiredOnCreate) {
            if (field(patch, f).isNull()) return out.reject("validation_failed", null);
        }
        String createdAt = patch.has("createdAt") ? patch.remove("createdAt").asString() : null;
        ObjectNode fields = defaults(entity);
        fields.setAll(patch);

        switch (entity) {
            case NOTEBOOK -> {
                fields.put("kind", "regular");
                fields.put("ownerId", userId.toString());
                StoredRecord rec = insert(NOTEBOOK, id, fields, userId, createdAt, now);
                insertMember(id, userId, "owner", userId, createdAt, now);
                return out.ok(rec);
            }
            case NOTE -> {
                StoredRecord nb = store.find(NOTEBOOK, UUID.fromString(fields.get("notebookId").asString())).orElse(null);
                if (nb == null) return out.reject("parent_not_found", null);
                if (nb.deleted) return out.reject("parent_deleted", null);
                if (!canEditIn(userId, nb.id)) return out.reject("forbidden", null);
                if (field(fields, "editedAt").isNull()) fields.put("editedAt", createdAt != null ? createdAt : now.toString());
                return out.ok(insert(NOTE, id, fields, userId, createdAt, now));
            }
            case BLOCK, ATTACHMENT -> {
                StoredRecord note = store.find(NOTE, UUID.fromString(fields.get("noteId").asString())).orElse(null);
                if (note == null) return out.reject("parent_not_found", null);
                if (note.deleted) return out.reject("parent_deleted", null);
                if (!canEditNote(userId, note)) return out.reject("forbidden", null);
                return out.ok(insert(entity, id, fields, userId, createdAt, now));
            }
            case TAG -> {
                fields.put("ownerId", userId.toString());
                return out.ok(insert(TAG, id, fields, userId, createdAt, now));
            }
            case NOTE_TAG -> {
                UUID noteId = UUID.fromString(fields.get("noteId").asString());
                UUID tagId = UUID.fromString(fields.get("tagId").asString());
                if (!id.equals(DerivedIds.noteTag(noteId, tagId))) return out.reject("validation_failed", null);
                StoredRecord note = store.find(NOTE, noteId).orElse(null);
                StoredRecord tag = store.find(TAG, tagId).orElse(null);
                if (note == null || tag == null) return out.reject("parent_not_found", null);
                if (note.deleted || tag.deleted) return out.reject("parent_deleted", null);
                if (!canRead(userId, note) || !userId.equals(tag.ownerId())) return out.reject("forbidden", null);
                fields.put("ownerId", userId.toString());
                return out.ok(insert(NOTE_TAG, id, fields, userId, createdAt, now));
            }
            default -> {
                return out.reject("validation_failed", null);
            }
        }
    }

    // ======================================================= operacje poza push (konta, profile)

    /** Tworzy Skrzynkę nowego użytkownika (wraz z członkostwem właściciela). */
    public UUID createInbox(UUID userId, UUID notebookId) {
        store.lockForWrite();
        Instant now = now();
        ObjectNode fields = defaults(NOTEBOOK);
        fields.put("kind", "inbox");
        fields.put("name", "Skrzynka");
        fields.put("ownerId", userId.toString());
        insert(NOTEBOOK, notebookId, fields, userId, null, now);
        insertMember(notebookId, userId, "owner", userId, null, now);
        return notebookId;
    }

    /** Aktualizuje nazwę wyświetlaną w rekordach członkostwa użytkownika. */
    public void renameMember(UUID userId, String displayName) {
        store.lockForWrite();
        Instant now = now();
        List<StoredRecord> memberships = new ArrayList<>(store.membershipsOf(userId));
        memberships.addAll(store.noteMembershipsOf(userId));
        for (StoredRecord m : memberships) {
            ObjectNode p = F.objectNode();
            p.put("displayName", displayName);
            applyFields(m, p, userId, false, now);
        }
    }

    /** Dodaje członka notatnika albo zmienia jego rolę (także przywraca usunięte członkostwo). */
    public StoredRecord putMember(UUID actor, UUID notebookId, UUID userId, String role) {
        store.lockForWrite();
        Instant now = now();
        UUID id = DerivedIds.notebookMember(notebookId, userId);
        Optional<StoredRecord> existing = store.find(NOTEBOOK_MEMBER, id);
        if (existing.isEmpty()) {
            insertMember(notebookId, userId, role, actor, null, now);
            return store.find(NOTEBOOK_MEMBER, id).orElseThrow();
        }
        StoredRecord m = existing.get();
        ObjectNode p = F.objectNode();
        p.put("role", role);
        p.put("displayName", store.displayName(userId).orElse(""));
        p.put("deleted", false);
        applyFields(m, p, actor, false, now);
        return m;
    }

    /** Przekazuje notatnik innemu członkowi: on zostaje właścicielem, dotychczasowy właściciel — edytorem. */
    public void transferOwnership(UUID actor, UUID notebookId, UUID newOwner) {
        store.lockForWrite();
        putMember(actor, notebookId, newOwner, "owner");
        putMember(actor, notebookId, actor, "editor");
        StoredRecord notebook = store.find(NOTEBOOK, notebookId).orElseThrow();
        ObjectNode p = F.objectNode();
        p.put("ownerId", newOwner.toString());
        applyFields(notebook, p, actor, false, now());
    }

    /** Usuwa członkostwo (tombstone — klient usuwa wtedy lokalnie cały notatnik). */
    public void removeMember(UUID actor, UUID notebookId, UUID userId) {
        store.lockForWrite();
        store.find(NOTEBOOK_MEMBER, DerivedIds.notebookMember(notebookId, userId))
                .filter(m -> !m.deleted)
                .ifPresent(m -> markDeleted(m, actor, now()));
        // Klient usuwa teraz u siebie cały notatnik; notatki udostępnione tej osobie osobno musi dostać jeszcze raz
        for (StoredRecord m : store.noteMembershipsOf(userId)) {
            if (notebookId.equals(notebookOf(m))) store.resendNote(m.noteId());
        }
    }

    /** Daje dostęp do jednej notatki albo zmienia rolę (także przywraca odebrany dostęp). */
    public void putNoteMember(UUID actor, UUID noteId, UUID userId, String role) {
        store.lockForWrite();
        Instant now = now();
        UUID id = DerivedIds.noteMember(noteId, userId);
        Optional<StoredRecord> existing = store.find(NOTE_MEMBER, id);
        boolean gained = existing.filter(m -> !m.deleted).isEmpty();
        ObjectNode f = F.objectNode();
        f.put("role", role);
        f.put("displayName", store.displayName(userId).orElse(""));
        f.put("ownerName", store.displayName(actor).orElse(""));
        if (existing.isPresent()) {
            f.put("deleted", false);
            applyFields(existing.get(), f, actor, false, now);
        } else {
            f.put("noteId", noteId.toString());
            f.put("userId", userId.toString());
            insert(NOTE_MEMBER, id, f, actor, null, now);
        }
        if (gained) store.resendNote(noteId);
    }

    /** Odbiera dostęp do notatki (tombstone — klient tej osoby usuwa notatkę u siebie). */
    public void removeNoteMember(UUID actor, UUID noteId, UUID userId) {
        store.lockForWrite();
        store.find(NOTE_MEMBER, DerivedIds.noteMember(noteId, userId))
                .filter(m -> !m.deleted)
                .ifPresent(m -> markDeleted(m, actor, now()));
    }

    /**
     * Wstawia gotowy rekord (np. z przypadków testowych), licząc tylko kolumny pomocnicze.
     * Rodzice muszą być wstawieni wcześniej.
     */
    public void importRecord(StoredRecord rec) {
        rec.scopeNotebookId = notebookOf(rec);
        store.insert(rec);
    }

    // =============================================================================== uprawnienia

    private Optional<String> role(UUID userId, UUID notebookId) {
        return notebookId == null ? Optional.empty() : store.memberRole(notebookId, userId);
    }

    private boolean canEditIn(UUID userId, UUID notebookId) {
        return role(userId, notebookId).filter(r -> r.equals("owner") || r.equals("editor")).isPresent();
    }

    /** Pisanie w notatce: przez rolę w notatniku albo na samą notatkę. */
    private boolean canEditNote(UUID userId, StoredRecord note) {
        return canEditIn(userId, note.uuid("notebookId")) || store.noteRole(note.id, userId).filter("editor"::equals).isPresent();
    }

    /** Notatnik, od którego rekord dziedziczy uprawnienia; null = rekord prywatny lub nieznany rodzic. */
    private UUID notebookOf(StoredRecord rec) {
        return switch (rec.entity) {
            case NOTEBOOK -> rec.id;
            case NOTEBOOK_MEMBER, NOTE -> rec.uuid("notebookId");
            case BLOCK, ATTACHMENT, NOTE_MEMBER -> store.find(NOTE, rec.noteId()).map(n -> n.uuid("notebookId")).orElse(null);
            default -> null;
        };
    }

    private boolean canRead(UUID userId, StoredRecord rec) {
        if (rec.entity.isPersonal()) return userId.equals(rec.ownerId());
        UUID noteId = switch (rec.entity) {
            case NOTE -> rec.id;
            case BLOCK, ATTACHMENT -> rec.noteId();
            default -> null;
        };
        if (noteId != null && store.noteRole(noteId, userId).isPresent()) return true;
        return role(userId, notebookOf(rec)).isPresent();
    }

    private String checkWrite(UUID userId, StoredRecord rec, ObjectNode patch) {
        switch (rec.entity) {
            case NOTEBOOK -> {
                if (!role(userId, rec.id).filter("owner"::equals).isPresent()) return "forbidden";
                if ("inbox".equals(rec.string("kind")) && Json.isTrue(patch, "deleted")) return "forbidden";
                return null;
            }
            case NOTE -> {
                if (!canEditIn(userId, rec.uuid("notebookId"))) {
                    if (!canEditNote(userId, rec)) return "forbidden";
                    for (String f : Json.names(patch)) if (!SHARED_NOTE_FIELDS.contains(f)) return "forbidden";
                    return null;
                }
                if (patch.has("notebookId") && !same(patch.get("notebookId"), field(rec.data, "notebookId"))) {
                    StoredRecord target = store.find(NOTEBOOK, UUID.fromString(patch.get("notebookId").asString())).orElse(null);
                    if (target == null) return "parent_not_found";
                    if (target.deleted) return "parent_deleted";
                    if (!canEditIn(userId, target.id)) return "forbidden";
                }
                return null;
            }
            case BLOCK, ATTACHMENT -> {
                StoredRecord note = store.find(NOTE, rec.noteId()).orElse(null);
                if (note == null || !canEditNote(userId, note)) return "forbidden";
                if (note.deleted) return "parent_deleted";
                return null;
            }
            case TAG, NOTE_TAG -> {
                return userId.equals(rec.ownerId()) ? null : "forbidden";
            }
            default -> {
                return "validation_failed";
            }
        }
    }

    // =============================================================================== zapis

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }

    private ObjectNode defaults(EntityType entity) {
        ObjectNode d = F.objectNode();
        for (String f : entity.fields) d.putNull(f);
        switch (entity) {
            case NOTE -> d.put("pinned", false);
            case BLOCK -> {
                d.put("type", "paragraph");
                d.put("text", "");
                d.set("marks", F.arrayNode());
                d.put("indent", 0);
                d.put("checked", false);
            }
            default -> {
            }
        }
        return d;
    }

    private StoredRecord insert(EntityType entity, UUID id, ObjectNode fields, UUID userId, String createdAt, Instant now) {
        StoredRecord r = new StoredRecord(entity, id);
        r.data = F.objectNode();
        for (String f : entity.fields) r.data.set(f, field(fields, f).deepCopy());
        r.version = 1;
        r.contentVersion = entity == BLOCK ? 1L : null;
        r.seq = store.nextSeq();
        r.createdAt = createdAt != null ? StoredRecord.parseInstant(createdAt) : now;
        r.createdBy = userId;
        r.updatedAt = now;
        r.updatedBy = userId;
        r.deleted = false;
        r.scopeNotebookId = notebookOf(r);
        store.insert(r);
        return r;
    }

    private void insertMember(UUID notebookId, UUID userId, String role, UUID actor, String createdAt, Instant now) {
        ObjectNode m = F.objectNode();
        m.put("notebookId", notebookId.toString());
        m.put("userId", userId.toString());
        m.put("role", role);
        m.put("displayName", store.displayName(userId).orElse(""));
        insert(NOTEBOOK_MEMBER, DerivedIds.notebookMember(notebookId, userId), m, actor, createdAt, now);
    }

    private void touch(StoredRecord rec, UUID userId, Instant now) {
        rec.version += 1;
        rec.seq = store.nextSeq();
        rec.updatedAt = now;
        rec.updatedBy = userId;
    }

    private void save(StoredRecord rec) {
        rec.scopeNotebookId = notebookOf(rec);
        store.update(rec);
    }

    /** Nadpisuje pola, które się różnią; bez różnic — bez nowej wersji. */
    private void applyFields(StoredRecord rec, ObjectNode patch, UUID userId, boolean contentChanged, Instant now) {
        boolean changed = false;
        for (String f : Json.names(patch)) {
            JsonNode v = patch.get(f);
            if (f.equals("createdAt")) continue;
            if (f.equals("deleted")) {
                if (rec.deleted != v.booleanValue()) {
                    rec.deleted = v.booleanValue();
                    changed = true;
                }
            } else if (!same(field(rec.data, f), v)) {
                rec.data.set(f, v.deepCopy());
                changed = true;
            }
        }
        if (!changed) return;
        touch(rec, userId, now);
        if (contentChanged) rec.contentVersion = rec.version;
        save(rec);
    }

    /** Trwałe usunięcie z kaskadą: notatka → bloki, załączniki, noteTag, noteMember; tag → noteTag; notatnik → członkostwa. */
    private void markDeleted(StoredRecord rec, UUID userId, Instant now) {
        rec.deleted = true;
        touch(rec, userId, now);
        save(rec);
        store.deleteLiveChildren(rec.entity, rec.id, userId, now);
    }

    /**
     * Po przeniesieniu notatki: bloki i załączniki dostają nowy seq (bez nowej wersji), a członkowie
     * starego notatnika bez dostępu do nowego (ani do samej notatki) — wpisy utraty dostępu.
     */
    private void afterNoteMove(StoredRecord note, UUID oldNotebookId) {
        store.moveNoteContent(note.id, note.uuid("notebookId"));
        Set<UUID> keep = new HashSet<>(store.memberIds(note.uuid("notebookId")));
        keep.addAll(store.noteMemberIds(note.id));
        List<UUID> lost = store.memberIds(oldNotebookId).stream()
                .filter(u -> !keep.contains(u))
                .sorted(Comparator.comparing(UUID::toString))
                .toList();
        if (lost.isEmpty()) return;
        List<StoredRecord> children = store.liveChildren(NOTE, note.id).stream()
                .filter(r -> r.entity == BLOCK || r.entity == ATTACHMENT)
                .sorted(BY_ENTITY_AND_ID)
                .toList();
        for (UUID userId : lost) {
            store.addRevocation(store.nextSeq(), userId, NOTE, note.id);
            for (StoredRecord c : children) store.addRevocation(store.nextSeq(), userId, c.entity, c.id);
        }
    }

    private StoredRecord insertConflictCopy(UUID userId, UUID opId, StoredRecord rec, ObjectNode patch, Instant now) {
        String next = store.nextLiveBlock(rec.noteId(), rec.position()).map(StoredRecord::position).orElse(null);
        ObjectNode fields = rec.data.deepCopy();
        for (String f : Json.names(patch)) {
            if (!f.equals("createdAt") && !f.equals("deleted")) fields.set(f, patch.get(f).deepCopy());
        }
        fields.put("position", FractionalIndex.keyBetween(rec.position(), next));
        fields.put("conflictOf", rec.id.toString());
        return insert(BLOCK, DerivedIds.conflictCopy(opId), fields, userId, null, now);
    }

    // =============================================================================== wyniki

    private static ObjectNode result(UUID opId, String status, String reason, StoredRecord record, StoredRecord copy) {
        // Puste pola są pomijane (PushResult w openapi.yaml)
        ObjectNode r = F.objectNode();
        r.put("opId", opId.toString());
        r.put("status", status);
        if (reason != null) r.put("reason", reason);
        if (record != null) r.set("record", record.toJson());
        if (copy != null) r.set("conflictCopy", copy.toJson());
        return r;
    }

    private final class Outcome {
        private final UUID opId;
        private final UUID userId;

        Outcome(UUID opId, UUID userId) {
            this.opId = opId;
            this.userId = userId;
        }

        ObjectNode ok(StoredRecord rec) {
            return result(opId, "applied", null, rec, null);
        }

        ObjectNode conflict(StoredRecord rec, StoredRecord copy) {
            return result(opId, "conflict", null, rec, copy);
        }

        /** Rekord jest zwracany tylko, jeśli użytkownik może go czytać. */
        ObjectNode reject(String reason, StoredRecord rec) {
            return result(opId, "rejected", reason, rec != null && canRead(userId, rec) ? rec : null, null);
        }
    }
}

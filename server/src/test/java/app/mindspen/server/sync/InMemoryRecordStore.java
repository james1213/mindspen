package app.mindspen.server.sync;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import tools.jackson.databind.node.ObjectNode;

/** Magazyn w pamięci — do szybkich testów silnika bez bazy. */
public class InMemoryRecordStore implements RecordStore {

    public record Revocation(long seq, UUID userId, EntityType entity, UUID recordId) {
    }

    private final Map<String, StoredRecord> records = new LinkedHashMap<>();
    private final Map<UUID, ProcessedOp> processed = new HashMap<>();
    private final Map<UUID, String> users = new HashMap<>();
    public final List<Revocation> revocations = new ArrayList<>();
    public long seq;

    public void addUser(UUID id, String displayName) {
        users.put(id, displayName);
    }

    public List<StoredRecord> all() {
        return records.values().stream().map(StoredRecord::copy).toList();
    }

    private static String key(EntityType e, UUID id) {
        return e.json + ":" + id;
    }

    private Stream<StoredRecord> live() {
        return records.values().stream().filter(r -> !r.deleted);
    }

    @Override
    public void lockForWrite() {
    }

    @Override
    public long nextSeq() {
        return ++seq;
    }

    @Override
    public Optional<StoredRecord> find(EntityType entity, UUID id) {
        return Optional.ofNullable(records.get(key(entity, id))).map(StoredRecord::copy);
    }

    @Override
    public void insert(StoredRecord r) {
        if (records.containsKey(key(r.entity, r.id))) throw new IllegalStateException("duplikat " + r.id);
        records.put(key(r.entity, r.id), r.copy());
    }

    @Override
    public void update(StoredRecord r) {
        if (!records.containsKey(key(r.entity, r.id))) throw new IllegalStateException("brak " + r.id);
        records.put(key(r.entity, r.id), r.copy());
    }

    private Stream<StoredRecord> liveMembers(UUID notebookId) {
        return live().filter(r -> r.entity == EntityType.NOTEBOOK_MEMBER && notebookId.equals(r.uuid("notebookId")));
    }

    @Override
    public Optional<String> memberRole(UUID notebookId, UUID userId) {
        return liveMembers(notebookId).filter(r -> userId.equals(r.uuid("userId"))).map(r -> r.string("role")).findFirst();
    }

    @Override
    public Set<UUID> memberIds(UUID notebookId) {
        if (notebookId == null) return Set.of();
        return liveMembers(notebookId).map(r -> r.uuid("userId")).collect(Collectors.toSet());
    }

    @Override
    public List<StoredRecord> membershipsOf(UUID userId) {
        return live().filter(r -> r.entity == EntityType.NOTEBOOK_MEMBER && userId.equals(r.uuid("userId")))
                .map(StoredRecord::copy).toList();
    }

    private Stream<StoredRecord> liveNoteMembers() {
        return live().filter(r -> r.entity == EntityType.NOTE_MEMBER);
    }

    @Override
    public Optional<String> noteRole(UUID noteId, UUID userId) {
        return liveNoteMembers().filter(r -> noteId.equals(r.noteId()) && userId.equals(r.uuid("userId"))).map(r -> r.string("role")).findFirst();
    }

    @Override
    public Set<UUID> noteMemberIds(UUID noteId) {
        return liveNoteMembers().filter(r -> noteId.equals(r.noteId())).map(r -> r.uuid("userId")).collect(Collectors.toSet());
    }

    @Override
    public List<StoredRecord> noteMembershipsOf(UUID userId) {
        return liveNoteMembers().filter(r -> userId.equals(r.uuid("userId"))).map(StoredRecord::copy).toList();
    }

    @Override
    public void resendNote(UUID noteId) {
        live().filter(r -> r.entity == EntityType.NOTE ? r.id.equals(noteId) : r.entity != EntityType.NOTE_TAG && noteId.equals(r.noteId()))
                .map(StoredRecord::copy).sorted(BY_ENTITY_AND_ID).forEach(r -> {
                    r.seq = nextSeq();
                    update(r);
                });
    }

    @Override
    public List<StoredRecord> liveChildren(EntityType parentEntity, UUID parentId) {
        return live().filter(r -> switch (parentEntity) {
            case NOTE -> (r.entity == EntityType.BLOCK || r.entity == EntityType.ATTACHMENT || r.entity == EntityType.NOTE_TAG
                    || r.entity == EntityType.NOTE_MEMBER)
                    && parentId.equals(r.noteId());
            case TAG -> r.entity == EntityType.NOTE_TAG && parentId.equals(r.uuid("tagId"));
            case NOTEBOOK -> r.entity == EntityType.NOTEBOOK_MEMBER && parentId.equals(r.uuid("notebookId"));
            default -> false;
        }).map(StoredRecord::copy).toList();
    }

    private static final Comparator<StoredRecord> BY_ENTITY_AND_ID = Comparator.comparing(r -> r.entity.json + r.id);

    @Override
    public void moveNoteContent(UUID noteId, UUID notebookId) {
        liveChildren(EntityType.NOTE, noteId).stream().filter(r -> r.entity != EntityType.NOTE_TAG)
                .sorted(BY_ENTITY_AND_ID).forEach(r -> {
                    r.seq = nextSeq();
                    r.scopeNotebookId = notebookId;
                    update(r);
                });
    }

    @Override
    public void deleteLiveChildren(EntityType parentEntity, UUID parentId, UUID userId, Instant now) {
        liveChildren(parentEntity, parentId).stream().sorted(BY_ENTITY_AND_ID).forEach(r -> {
            r.deleted = true;
            r.version += 1;
            r.seq = nextSeq();
            r.updatedAt = now;
            r.updatedBy = userId;
            update(r);
        });
    }

    @Override
    public boolean hasLiveNotes(UUID notebookId) {
        return live().anyMatch(r -> r.entity == EntityType.NOTE && notebookId.equals(r.uuid("notebookId")));
    }

    @Override
    public Optional<StoredRecord> nextLiveBlock(UUID noteId, String afterPosition) {
        return live()
                .filter(r -> r.entity == EntityType.BLOCK && noteId.equals(r.noteId()) && r.position().compareTo(afterPosition) > 0)
                .min(Comparator.comparing(StoredRecord::position).thenComparing(r -> r.id.toString()))
                .map(StoredRecord::copy);
    }

    @Override
    public Optional<ProcessedOp> processed(UUID opId) {
        return Optional.ofNullable(processed.get(opId)).map(p -> new ProcessedOp(p.userId(), p.result().deepCopy()));
    }

    @Override
    public void saveProcessed(UUID opId, UUID userId, ObjectNode result, Instant now) {
        processed.put(opId, new ProcessedOp(userId, result.deepCopy()));
    }

    @Override
    public void addRevocation(long seq, UUID userId, EntityType entity, UUID recordId) {
        revocations.add(new Revocation(seq, userId, entity, recordId));
    }

    @Override
    public Optional<String> displayName(UUID userId) {
        return Optional.ofNullable(users.get(userId));
    }
}

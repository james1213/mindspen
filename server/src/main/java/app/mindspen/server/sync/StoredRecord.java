package app.mindspen.server.sync;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import static app.mindspen.server.sync.Json.F;

/** Synchronizowany rekord: pola encji w {@link #data}, meta w polach klasy. */
public final class StoredRecord {

    public final EntityType entity;
    public final UUID id;
    public ObjectNode data;
    public long version;
    /** Tylko bloki: wersja, w której ostatnio zmieniły się text/marks. */
    public Long contentVersion;
    public long seq;
    public Instant createdAt;
    public UUID createdBy;
    public Instant updatedAt;
    public UUID updatedBy;
    public boolean deleted;
    /** Notatnik dający dostęp do rekordu (null = rekord prywatny). Liczony przez silnik. */
    public UUID scopeNotebookId;

    public StoredRecord(EntityType entity, UUID id) {
        this.entity = entity;
        this.id = id;
    }

    public UUID uuid(String field) {
        JsonNode v = data.get(field);
        return v == null || v.isNull() ? null : UUID.fromString(v.asString());
    }

    public String string(String field) {
        JsonNode v = data.get(field);
        return v == null || v.isNull() ? null : v.asString();
    }

    public boolean isNull(String field) {
        JsonNode v = data.get(field);
        return v == null || v.isNull();
    }

    public UUID ownerId() {
        return entity.isPersonal() ? uuid("ownerId") : null;
    }

    public UUID memberUserId() {
        return entity == EntityType.NOTEBOOK_MEMBER || entity == EntityType.NOTE_MEMBER ? uuid("userId") : null;
    }

    public UUID noteId() {
        return switch (entity) {
            case BLOCK, ATTACHMENT, NOTE_TAG, NOTE_MEMBER -> uuid("noteId");
            default -> null;
        };
    }

    public String position() {
        return entity == EntityType.BLOCK ? string("position") : null;
    }

    public StoredRecord copy() {
        StoredRecord r = new StoredRecord(entity, id);
        r.data = data.deepCopy();
        r.version = version;
        r.contentVersion = contentVersion;
        r.seq = seq;
        r.createdAt = createdAt;
        r.createdBy = createdBy;
        r.updatedAt = updatedAt;
        r.updatedBy = updatedBy;
        r.deleted = deleted;
        r.scopeNotebookId = scopeNotebookId;
        return r;
    }

    /** Postać JSON zgodna ze schematem *Record z openapi.yaml. */
    public ObjectNode toJson() {
        ObjectNode n = F.objectNode();
        n.put("id", id.toString());
        n.put("entity", entity.json);
        for (String f : entity.fields) n.set(f, Json.field(data, f).deepCopy());
        if (entity == EntityType.BLOCK) n.put("contentVersion", contentVersion);
        n.put("version", version);
        n.put("seq", seq);
        n.put("createdAt", createdAt.toString());
        n.put("createdBy", createdBy.toString());
        n.put("updatedAt", updatedAt.toString());
        n.put("updatedBy", updatedBy.toString());
        n.put("deleted", deleted);
        return n;
    }

    /** Odwrotność {@link #toJson()} — do wczytywania przypadków testowych. */
    public static StoredRecord fromJson(JsonNode n) {
        EntityType entity = EntityType.fromJson(n.get("entity").asString()).orElseThrow();
        StoredRecord r = new StoredRecord(entity, UUID.fromString(n.get("id").asString()));
        r.data = F.objectNode();
        for (String f : entity.fields) r.data.set(f, n.get(f) == null ? F.nullNode() : n.get(f).deepCopy());
        r.contentVersion = entity == EntityType.BLOCK ? n.get("contentVersion").longValue() : null;
        r.version = n.get("version").longValue();
        r.seq = n.get("seq").longValue();
        r.createdAt = parseInstant(n.get("createdAt").asString());
        r.createdBy = UUID.fromString(n.get("createdBy").asString());
        r.updatedAt = parseInstant(n.get("updatedAt").asString());
        r.updatedBy = UUID.fromString(n.get("updatedBy").asString());
        r.deleted = n.get("deleted").booleanValue();
        return r;
    }

    public static Instant parseInstant(String s) {
        return OffsetDateTime.parse(s).toInstant();
    }
}

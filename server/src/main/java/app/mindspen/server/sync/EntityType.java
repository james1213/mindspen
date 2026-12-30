package app.mindspen.server.sync;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Rodzaje synchronizowanych rekordów i ich pola — zgodnie z api/openapi.yaml. */
public enum EntityType {

    NOTEBOOK("notebook",
            List.of("kind", "name", "icon", "ownerId"),
            Set.of("name", "icon", "createdAt", "deleted"),
            List.of(),
            List.of("name")),
    NOTEBOOK_MEMBER("notebookMember",
            List.of("notebookId", "userId", "role", "displayName"),
            null, // tylko serwer, przez /notebooks/{id}/members
            List.of(),
            List.of()),
    NOTE("note",
            List.of("notebookId", "title", "pinned", "trashedAt", "editedAt"),
            Set.of("notebookId", "title", "pinned", "trashedAt", "editedAt", "createdAt", "deleted"),
            List.of(),
            List.of("notebookId")),
    BLOCK("block",
            List.of("noteId", "position", "type", "text", "marks", "level", "indent", "checked", "language",
                    "attachmentId", "conflictOf", "groupId"),
            Set.of("noteId", "position", "type", "text", "marks", "level", "indent", "checked", "language",
                    "attachmentId", "conflictOf", "groupId", "createdAt", "deleted"),
            List.of("noteId"),
            List.of("noteId", "position")),
    TAG("tag",
            List.of("ownerId", "name"),
            Set.of("name", "createdAt", "deleted"),
            List.of(),
            List.of("name")),
    NOTE_TAG("noteTag",
            List.of("ownerId", "noteId", "tagId"),
            Set.of("noteId", "tagId", "createdAt", "deleted"),
            List.of("noteId", "tagId"),
            List.of("noteId", "tagId")),
    ATTACHMENT("attachment",
            List.of("noteId", "sha256", "mimeType", "fileName", "size", "width", "height", "thumbnailSha256"),
            Set.of("noteId", "sha256", "mimeType", "fileName", "size", "width", "height", "thumbnailSha256",
                    "createdAt", "deleted"),
            List.of("noteId", "sha256", "mimeType", "fileName", "size", "width", "height", "thumbnailSha256"),
            List.of("noteId", "sha256", "mimeType", "fileName", "size")),
    NOTE_MEMBER("noteMember",
            List.of("noteId", "userId", "role", "displayName", "ownerName"),
            null, // tylko serwer, przez /notes/{id}/members
            List.of(),
            List.of());

    /** Nazwa w JSON (pole `entity`). */
    public final String json;
    /** Pola encji w kolejności z openapi.yaml (bez pól meta i bez contentVersion). */
    public final List<String> fields;
    /** Pola dozwolone w łatce; null = encji nie zmienia się przez push. */
    public final Set<String> patchFields;
    /** Pola niezmienne po utworzeniu (oprócz createdAt, niezmiennego zawsze). */
    public final List<String> immutable;
    public final List<String> requiredOnCreate;

    EntityType(String json, List<String> fields, Set<String> patchFields, List<String> immutable,
               List<String> requiredOnCreate) {
        this.json = json;
        this.fields = fields;
        this.patchFields = patchFields;
        this.immutable = immutable;
        this.requiredOnCreate = requiredOnCreate;
    }

    public static Optional<EntityType> fromJson(String name) {
        return Arrays.stream(values()).filter(e -> e.json.equals(name)).findFirst();
    }

    public boolean isPersonal() {
        return this == TAG || this == NOTE_TAG;
    }
}

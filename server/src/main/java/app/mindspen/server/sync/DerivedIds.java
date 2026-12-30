package app.mindspen.server.sync;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Identyfikatory wyliczane deterministycznie — api/README.md, rozdział 2. */
public final class DerivedIds {

    private DerivedIds() {
    }

    /** UUIDv3 = MD5 z bajtów UTF-8 nazwy, bez przestrzeni nazw. */
    public static UUID nameUuid(String name) {
        return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
    }

    public static UUID conflictCopy(UUID opId) {
        return nameUuid("conflict-copy:" + opId);
    }

    public static UUID noteTag(UUID noteId, UUID tagId) {
        return nameUuid("note-tag:" + noteId + ":" + tagId);
    }

    public static UUID notebookMember(UUID notebookId, UUID userId) {
        return nameUuid("notebook-member:" + notebookId + ":" + userId);
    }

    public static UUID noteMember(UUID noteId, UUID userId) {
        return nameUuid("note-member:" + noteId + ":" + userId);
    }
}

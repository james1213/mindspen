package app.mindspen.server.sync;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import tools.jackson.databind.node.ObjectNode;

/**
 * Magazyn rekordów używany przez {@link SyncEngine}. Implementacje: PostgreSQL (produkcja)
 * i pamięć (testy). Zwracane rekordy są kopiami — zmiany trzeba zapisać przez {@link #update}.
 */
public interface RecordStore {

    /** Blokada zapisu: wszystkie zapisy synchronizacji idą po kolei, więc seq rośnie w kolejności commitów. */
    void lockForWrite();

    long nextSeq();

    Optional<StoredRecord> find(EntityType entity, UUID id);

    void insert(StoredRecord record);

    void update(StoredRecord record);

    /** Rola użytkownika w notatniku (z żywego rekordu notebookMember). */
    Optional<String> memberRole(UUID notebookId, UUID userId);

    /** Użytkownicy z jakąkolwiek rolą w notatniku. */
    Set<UUID> memberIds(UUID notebookId);

    /** Żywe rekordy notebookMember danego użytkownika. */
    List<StoredRecord> membershipsOf(UUID userId);

    /** Rola nadana na pojedynczą notatkę (z żywego rekordu noteMember). */
    Optional<String> noteRole(UUID noteId, UUID userId);

    /** Użytkownicy z dostępem nadanym na tę notatkę. */
    Set<UUID> noteMemberIds(UUID noteId);

    /** Żywe rekordy noteMember danego użytkownika. */
    List<StoredRecord> noteMembershipsOf(UUID userId);

    /** Nadaje nowy seq (bez nowej wersji) notatce, jej treści i członkom — kto właśnie dostał dostęp, pobierze je w zwykłym pull. */
    void resendNote(UUID noteId);

    /**
     * Żywe rekordy podrzędne: notatka → block, attachment, noteTag, noteMember; tag → noteTag;
     * notatnik → notebookMember.
     */
    List<StoredRecord> liveChildren(EntityType parentEntity, UUID parentId);

    /**
     * Przenosi żywe bloki, załączniki i członków notatki do notatnika: nowy seq (kolejno po encji i id), bez nowej wersji.
     * Zbiorczo — przy usuwaniu dużego notatnika to dziesiątki tysięcy rekordów.
     */
    void moveNoteContent(UUID noteId, UUID notebookId);

    /** Usuwa (tombstone, nowa wersja i seq) wszystkie rekordy z {@link #liveChildren}, kolejno po encji i id. */
    void deleteLiveChildren(EntityType parentEntity, UUID parentId, UUID userId, Instant now);

    boolean hasLiveNotes(UUID notebookId);

    /** Pierwszy żywy blok notatki o pozycji ściśle większej niż podana. */
    Optional<StoredRecord> nextLiveBlock(UUID noteId, String afterPosition);

    Optional<ProcessedOp> processed(UUID opId);

    void saveProcessed(UUID opId, UUID userId, ObjectNode result, Instant now);

    void addRevocation(long seq, UUID userId, EntityType entity, UUID recordId);

    Optional<String> displayName(UUID userId);

    record ProcessedOp(UUID userId, ObjectNode result) {
    }
}

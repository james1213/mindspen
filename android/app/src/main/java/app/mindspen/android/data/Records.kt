package app.mindspen.android.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/*
 * Synchronizowane rekordy — te same klasy są tabelami Room i formatem JSON z api/openapi.yaml.
 * `version` to zawsze ostatnia wersja znana z serwera (0 = rekord jeszcze niewysłany);
 * lokalne, niewysłane zmiany są już naniesione na pola i czekają w tabeli outbox.
 */

/** Formatowanie fragmentu tekstu; `href` tylko dla linków (pomijany, gdy pusty). */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class Mark(
    val type: String,
    val start: Int,
    val end: Int,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val href: String? = null,
    /** Tylko dla `color`, `font`, `size` (api/README.md, rozdział 4). */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val value: String? = null,
)

@Entity(tableName = "notebooks")
@Serializable
data class NotebookRecord(
    @PrimaryKey val id: String,
    val entity: String = "notebook",
    val kind: String = "regular",
    val name: String,
    val icon: String? = null,
    val ownerId: String,
    val version: Long = 0,
    val seq: Long = 0,
    val createdAt: String,
    val createdBy: String,
    val updatedAt: String,
    val updatedBy: String,
    val deleted: Boolean = false,
)

@Entity(tableName = "members", indices = [Index("notebookId"), Index("userId")])
@Serializable
data class NotebookMemberRecord(
    @PrimaryKey val id: String,
    val entity: String = "notebookMember",
    val notebookId: String,
    val userId: String,
    val role: String,
    val displayName: String,
    val version: Long = 0,
    val seq: Long = 0,
    val createdAt: String,
    val createdBy: String,
    val updatedAt: String,
    val updatedBy: String,
    val deleted: Boolean = false,
)

@Entity(tableName = "notes", indices = [Index("notebookId"), Index("editedAt")])
@Serializable
data class NoteRecord(
    @PrimaryKey val id: String,
    val entity: String = "note",
    val notebookId: String,
    /** Tytuł nadany przez użytkownika; null = tytułem jest pierwsza niepusta linijka. */
    val title: String? = null,
    val pinned: Boolean = false,
    val trashedAt: String? = null,
    val editedAt: String,
    val version: Long = 0,
    val seq: Long = 0,
    val createdAt: String,
    val createdBy: String,
    val updatedAt: String,
    val updatedBy: String,
    val deleted: Boolean = false,
)

@Entity(tableName = "blocks", indices = [Index("noteId", "position")])
@Serializable
data class BlockRecord(
    @PrimaryKey val id: String,
    val entity: String = "block",
    val noteId: String,
    val position: String,
    val type: String = "paragraph",
    val text: String = "",
    val marks: List<Mark> = emptyList(),
    val level: Int? = null,
    val indent: Int = 0,
    val checked: Boolean = false,
    val language: String? = null,
    val attachmentId: String? = null,
    val conflictOf: String? = null,
    /** Grupa linii („blok” do przesuwania); null = zwykły ciągły tekst. */
    val groupId: String? = null,
    val contentVersion: Long = 0,
    val version: Long = 0,
    val seq: Long = 0,
    val createdAt: String,
    val createdBy: String,
    val updatedAt: String,
    val updatedBy: String,
    val deleted: Boolean = false,
)

@Entity(tableName = "tags")
@Serializable
data class TagRecord(
    @PrimaryKey val id: String,
    val entity: String = "tag",
    val ownerId: String,
    val name: String,
    val version: Long = 0,
    val seq: Long = 0,
    val createdAt: String,
    val createdBy: String,
    val updatedAt: String,
    val updatedBy: String,
    val deleted: Boolean = false,
)

@Entity(tableName = "note_tags", indices = [Index("noteId"), Index("tagId")])
@Serializable
data class NoteTagRecord(
    @PrimaryKey val id: String,
    val entity: String = "noteTag",
    val ownerId: String,
    val noteId: String,
    val tagId: String,
    val version: Long = 0,
    val seq: Long = 0,
    val createdAt: String,
    val createdBy: String,
    val updatedAt: String,
    val updatedBy: String,
    val deleted: Boolean = false,
)

@Entity(tableName = "attachments", indices = [Index("noteId")])
@Serializable
data class AttachmentRecord(
    @PrimaryKey val id: String,
    val entity: String = "attachment",
    val noteId: String,
    val sha256: String,
    val mimeType: String,
    val fileName: String,
    val size: Long,
    val width: Int? = null,
    val height: Int? = null,
    val thumbnailSha256: String? = null,
    val version: Long = 0,
    val seq: Long = 0,
    val createdAt: String,
    val createdBy: String,
    val updatedAt: String,
    val updatedBy: String,
    val deleted: Boolean = false,
)

/** Dostęp do pojedynczej notatki (api/README.md, rozdział 5); zmienia go tylko serwer. */
@Entity(tableName = "note_members", indices = [Index("noteId"), Index("userId")])
@Serializable
data class NoteMemberRecord(
    @PrimaryKey val id: String,
    val entity: String = "noteMember",
    val noteId: String,
    val userId: String,
    /** editor / viewer */
    val role: String,
    val displayName: String,
    /** Kto udostępnił. */
    val ownerName: String,
    val version: Long = 0,
    val seq: Long = 0,
    val createdAt: String,
    val createdBy: String,
    val updatedAt: String,
    val updatedBy: String,
    val deleted: Boolean = false,
)

/** Zmiana czekająca na wysłanie (api/README.md, rozdział 6.3). */
@Entity(tableName = "outbox", indices = [Index("entity", "recordId")])
data class OutboxEntry(
    @PrimaryKey val opId: String,
    val entity: String,
    val recordId: String,
    val baseVersion: Long,
    /** Łatka jako obiekt JSON (pole nieobecne = bez zmian, null = ustaw null). */
    val patch: String,
    /** Wpis wysłany co najmniej raz, wynik jeszcze nieznany — nie wolno go już zmieniać. */
    val inFlight: Boolean = false,
    val createdAt: Long,
)

/** Plik dodany na tym telefonie, który trzeba jeszcze wysłać na serwer (przed rekordem załącznika). */
@Entity(tableName = "uploads")
data class PendingUpload(@PrimaryKey val sha256: String, val createdAt: Long)

/** Proste ustawienia synchronizacji (np. kursor). */
@Entity(tableName = "sync_meta")
data class SyncMeta(@PrimaryKey val key: String, val value: String)

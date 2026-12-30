package app.mindspen.android.data

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Insert
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.Upsert
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import app.mindspen.android.core.AppJson

class Converters {
    // Jawny typ: KSP (Room) nie widzi metod generowanych przez wtyczkę kotlinx.serialization
    private val marks: KSerializer<List<Mark>> = ListSerializer(Mark.serializer())

    @TypeConverter
    fun marksToJson(value: List<Mark>): String = AppJson.encodeToString(marks, value)

    @TypeConverter
    fun marksFromJson(value: String): List<Mark> = AppJson.decodeFromString(marks, value)
}

/**
 * Indeks wyszukiwania: tekst bloków po ujednoliceniu (TextFold), utrzymywany przez LocalStore.
 * Osobna tabela zamiast indeksu na `blocks`, bo SQLite nie zamienia „ł” na „l”.
 */
@Fts4(notIndexed = ["blockId", "noteId"])
@Entity(tableName = "search")
data class SearchEntry(val blockId: String, val noteId: String, val text: String)

/** Liczba notatek w notatniku. */
data class NotebookCount(val notebookId: String, val notes: Int)

/** Notatka na liście: tytuł (własny albo pierwszy niepusty blok), podgląd; liczba zdjęć i plików, gdy brak tekstu. */
data class NoteListItem(
    @Embedded val note: NoteRecord,
    /** Tytuł do wyświetlenia (nazwa inna niż pole `title` notatki, które jest w [note]). */
    val heading: String?,
    val snippet: String?,
    val images: Int = 0,
    val files: Int = 0,
    /** Nazwa notatnika (bez Skrzynki) — pokazywana w widoku „Wszystkie notatki”. */
    val notebookName: String? = null,
    /** Notatnik jest udostępniony. */
    val notebookShared: Boolean = false,
    /** Komu udostępniono samą notatkę (imiona po przecinku); null — nikomu. */
    val sharedWith: String? = null,
    /** Kto udostępnił ją mnie; null — nikt (np. to moja notatka). */
    val sharedBy: String? = null,
)

/** Kolumny listy notatek: tytuł, podgląd, liczba zdjęć i plików, nazwa notatnika (wspólne dla wszystkich widoków). */
private const val NOTE_LIST_COLUMNS = """
    SELECT n.*,
        COALESCE(NULLIF(TRIM(n.title), ''), (SELECT b.text FROM blocks b WHERE b.noteId = n.id AND b.deleted = 0
         AND b.text != '' ORDER BY b.position, b.id LIMIT 1)) AS heading,
        CASE WHEN NULLIF(TRIM(n.title), '') IS NULL
            THEN (SELECT b.text FROM blocks b WHERE b.noteId = n.id AND b.deleted = 0 AND b.text != ''
                  ORDER BY b.position, b.id LIMIT 1 OFFSET 1)
            ELSE (SELECT b.text FROM blocks b WHERE b.noteId = n.id AND b.deleted = 0 AND b.text != ''
                  ORDER BY b.position, b.id LIMIT 1)
        END AS snippet,
        (SELECT COUNT(*) FROM blocks b WHERE b.noteId = n.id AND b.deleted = 0 AND b.type = 'image') AS images,
        (SELECT COUNT(*) FROM blocks b WHERE b.noteId = n.id AND b.deleted = 0 AND b.type = 'file') AS files,
        (SELECT CASE WHEN nb.kind = 'inbox' THEN NULL ELSE nb.name END FROM notebooks nb WHERE nb.id = n.notebookId) AS notebookName,
        (SELECT COUNT(*) > 1 FROM members nm WHERE nm.notebookId = n.notebookId AND nm.deleted = 0) AS notebookShared,
        (SELECT GROUP_CONCAT(s.displayName, ', ') FROM note_members s WHERE s.noteId = n.id AND s.deleted = 0) AS sharedWith,
        (SELECT s.ownerName FROM note_members s WHERE s.noteId = n.id AND s.deleted = 0 AND s.userId = :me) AS sharedBy
    FROM notes n
"""

/** Notatka, którą widzę tylko dlatego, że ktoś mi ją udostępnił — jej notatnika nie znam. */
private const val SHARED_WITH_ME = """
    (n.notebookId NOT IN (SELECT id FROM notebooks) AND n.id IN (SELECT noteId FROM note_members WHERE userId = :me AND deleted = 0))
"""

/**
 * Notatki, w których jest każde z [words] (początki słów, po ujednoliceniu) — także gdy są w różnych liniach albo
 * w tytule. Wpis indeksu to jedna linia, a FTS szuka wszystkich słów w jednym wpisie, więc każde słowo ma osobny
 * warunek. Kolejność jak na zwykłej liście i w koszu. [me] — zalogowana osoba.
 */
fun noteSearchQuery(
    words: List<String>, me: String, notebookId: String? = null, trash: Boolean = false, sharedWithMe: Boolean = false,
): SupportSQLiteQuery {
    val args = mutableListOf<Any>(me) // :me — zawsze pierwszy parametr zapytania
    val sql = buildString {
        append(NOTE_LIST_COLUMNS)
        append(" WHERE n.deleted = 0 AND n.trashedAt IS ${if (trash) "NOT NULL" else "NULL"}")
        if (sharedWithMe) append(" AND $SHARED_WITH_ME")
        if (trash) append(" AND NOT $SHARED_WITH_ME")
        if (notebookId != null) {
            append(" AND n.notebookId = ?")
            args += notebookId
        }
        for (word in words) {
            append(" AND n.id IN (SELECT noteId FROM search WHERE search MATCH ?)")
            args += "$word*"
        }
        append(if (trash) " ORDER BY n.trashedAt DESC" else " ORDER BY n.pinned DESC, n.editedAt DESC")
    }
    return SimpleSQLiteQuery(sql, args.toTypedArray())
}

@Dao
interface NotebookDao {
    @Query("SELECT * FROM notebooks WHERE id = :id")
    suspend fun get(id: String): NotebookRecord?

    @Upsert
    suspend fun upsert(record: NotebookRecord)

    @Upsert
    suspend fun upsertAll(records: List<NotebookRecord>)

    @Query("DELETE FROM notebooks WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT * FROM notebooks WHERE deleted = 0 ORDER BY CASE kind WHEN 'inbox' THEN 0 ELSE 1 END, name COLLATE NOCASE")
    fun observeAll(): Flow<List<NotebookRecord>>
}

@Dao
interface MemberDao {
    @Query("SELECT * FROM members WHERE id = :id")
    suspend fun get(id: String): NotebookMemberRecord?

    @Upsert
    suspend fun upsert(record: NotebookMemberRecord)

    @Upsert
    suspend fun upsertAll(records: List<NotebookMemberRecord>)

    @Query("DELETE FROM members WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT role FROM members WHERE notebookId = :notebookId AND userId = :userId AND deleted = 0")
    suspend fun role(notebookId: String, userId: String): String?

    @Query("SELECT * FROM members WHERE deleted = 0")
    fun observeAll(): Flow<List<NotebookMemberRecord>>
}

@Dao
interface NoteMemberDao {
    @Query("SELECT * FROM note_members WHERE id = :id")
    suspend fun get(id: String): NoteMemberRecord?

    @Upsert
    suspend fun upsertAll(records: List<NoteMemberRecord>)

    @Query("DELETE FROM note_members WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM note_members WHERE noteId IN (:noteIds)")
    suspend fun deleteForNotes(noteIds: List<String>)

    @Query("SELECT * FROM note_members WHERE noteId = :noteId AND deleted = 0 ORDER BY displayName")
    fun observeForNote(noteId: String): Flow<List<NoteMemberRecord>>
}

@Dao
interface NoteDao {
    @Query("SELECT * FROM notes WHERE id = :id")
    suspend fun get(id: String): NoteRecord?

    @Query("SELECT * FROM notes WHERE id IN (:ids)")
    suspend fun getAll(ids: List<String>): List<NoteRecord>

    @Upsert
    suspend fun upsert(record: NoteRecord)

    @Upsert
    suspend fun upsertAll(records: List<NoteRecord>)

    @Query("DELETE FROM notes WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM notes WHERE id IN (:ids)")
    suspend fun deleteAll(ids: List<String>)

    @Query("SELECT id FROM notes WHERE notebookId = :notebookId")
    suspend fun idsInNotebook(notebookId: String): List<String>

    /** Notatki poza koszem; [notebookId] = null — ze wszystkich notatników. */
    @Query(
        NOTE_LIST_COLUMNS + """
        WHERE n.deleted = 0 AND n.trashedAt IS NULL AND (:notebookId IS NULL OR n.notebookId = :notebookId)
        ORDER BY n.pinned DESC, n.editedAt DESC
        """
    )
    fun observeList(me: String, notebookId: String? = null): Flow<List<NoteListItem>>

    /** Notatki udostępnione mi pojedynczo. */
    @Query(
        NOTE_LIST_COLUMNS + " WHERE n.deleted = 0 AND n.trashedAt IS NULL AND " + SHARED_WITH_ME + " ORDER BY n.pinned DESC, n.editedAt DESC"
    )
    fun observeSharedWithMe(me: String): Flow<List<NoteListItem>>

    @Query("SELECT EXISTS(SELECT 1 FROM notes n WHERE n.deleted = 0 AND n.trashedAt IS NULL AND " + SHARED_WITH_ME + ")")
    fun observeAnySharedWithMe(me: String): Flow<Boolean>

    /** Wyszukiwanie: zapytanie z [noteSearchQuery]. Indeks `search` zmienia się zawsze razem z notatkami i liniami. */
    @RawQuery(observedEntities = [NoteRecord::class, BlockRecord::class, NotebookRecord::class, NoteMemberRecord::class])
    fun observeSearch(query: SupportSQLiteQuery): Flow<List<NoteListItem>>

    /** Kosz: od ostatnio usuniętych (bez cudzych notatek — ich kosz to sprawa właściciela). */
    @Query(
        NOTE_LIST_COLUMNS + """
        WHERE n.deleted = 0 AND n.trashedAt IS NOT NULL AND NOT """ + SHARED_WITH_ME + """
        ORDER BY n.trashedAt DESC
        """
    )
    fun observeTrash(me: String): Flow<List<NoteListItem>>

    @Query("SELECT * FROM notes WHERE deleted = 0 AND trashedAt IS NOT NULL")
    suspend fun trashed(): List<NoteRecord>

    /** Wszystkie notatki poza koszem. */
    @Query("SELECT * FROM notes WHERE deleted = 0 AND trashedAt IS NULL")
    suspend fun live(): List<NoteRecord>

    @Query("SELECT * FROM notes WHERE notebookId = :notebookId AND deleted = 0")
    suspend fun inNotebook(notebookId: String): List<NoteRecord>

    @Query("SELECT notebookId, COUNT(*) AS notes FROM notes WHERE deleted = 0 GROUP BY notebookId")
    suspend fun countsByNotebook(): List<NotebookCount>

    @Query("SELECT * FROM notes WHERE id = :id")
    fun observe(id: String): Flow<NoteRecord?>
}

@Dao
interface SearchDao {
    @Insert
    suspend fun insertAll(entries: List<SearchEntry>)

    // Kolumny blockId i noteId nie są indeksowane (FTS), więc każde usuwanie przegląda cały indeks —
    // dlatego tylko zbiorczo i tylko wtedy, gdy tekst naprawdę się zmienił (LocalStore.putMany)
    @Query("DELETE FROM search WHERE blockId IN (:blockIds)")
    suspend fun deleteBlocks(blockIds: List<String>)

    @Query("DELETE FROM search WHERE noteId IN (:noteIds)")
    suspend fun deleteNotes(noteIds: List<String>)
}

@Dao
interface BlockDao {
    @Query("SELECT * FROM blocks WHERE id = :id")
    suspend fun get(id: String): BlockRecord?

    @Query("SELECT * FROM blocks WHERE id IN (:ids)")
    suspend fun getAll(ids: List<String>): List<BlockRecord>

    @Upsert
    suspend fun upsert(record: BlockRecord)

    @Upsert
    suspend fun upsertAll(records: List<BlockRecord>)

    @Query("DELETE FROM blocks WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT * FROM blocks WHERE noteId = :noteId AND deleted = 0 ORDER BY position, id")
    fun observeForNote(noteId: String): Flow<List<BlockRecord>>

    @Query("SELECT * FROM blocks WHERE noteId = :noteId AND deleted = 0 ORDER BY position, id")
    suspend fun forNote(noteId: String): List<BlockRecord>

    @Query("DELETE FROM blocks WHERE noteId IN (:noteIds)")
    suspend fun deleteForNotes(noteIds: List<String>)
}

@Dao
interface TagDao {
    @Query("SELECT * FROM tags WHERE id = :id")
    suspend fun get(id: String): TagRecord?

    @Upsert
    suspend fun upsert(record: TagRecord)

    @Upsert
    suspend fun upsertAll(records: List<TagRecord>)

    @Query("SELECT * FROM tags WHERE deleted = 0")
    suspend fun all(): List<TagRecord>

    @Query("DELETE FROM tags WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface NoteTagDao {
    @Query("SELECT * FROM note_tags WHERE id = :id")
    suspend fun get(id: String): NoteTagRecord?

    @Upsert
    suspend fun upsert(record: NoteTagRecord)

    @Upsert
    suspend fun upsertAll(records: List<NoteTagRecord>)

    @Query("SELECT * FROM note_tags WHERE noteId = :noteId AND deleted = 0")
    suspend fun forNote(noteId: String): List<NoteTagRecord>

    @Query("DELETE FROM note_tags WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface AttachmentDao {
    @Query("SELECT * FROM attachments WHERE id = :id")
    suspend fun get(id: String): AttachmentRecord?

    @Query("SELECT * FROM attachments WHERE id IN (:ids)")
    suspend fun getAll(ids: List<String>): List<AttachmentRecord>

    @Upsert
    suspend fun upsert(record: AttachmentRecord)

    @Upsert
    suspend fun upsertAll(records: List<AttachmentRecord>)

    @Query("SELECT * FROM attachments WHERE noteId = :noteId AND deleted = 0")
    suspend fun forNote(noteId: String): List<AttachmentRecord>

    @Query("DELETE FROM attachments WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM attachments WHERE noteId IN (:noteIds)")
    suspend fun deleteForNotes(noteIds: List<String>)

    @Query("SELECT * FROM attachments WHERE id = :id AND deleted = 0")
    fun observe(id: String): Flow<AttachmentRecord?>
}

@Dao
interface UploadDao {
    @Upsert
    suspend fun upsert(upload: PendingUpload)

    @Query("SELECT * FROM uploads ORDER BY createdAt")
    suspend fun all(): List<PendingUpload>

    @Query("DELETE FROM uploads WHERE sha256 = :sha256")
    suspend fun delete(sha256: String)

    /** Pliki, do których nie odwołuje się żaden załącznik w telefonie. */
    @Query(
        "DELETE FROM uploads WHERE sha256 NOT IN (SELECT sha256 FROM attachments) " +
            "AND sha256 NOT IN (SELECT thumbnailSha256 FROM attachments WHERE thumbnailSha256 IS NOT NULL)",
    )
    suspend fun deleteUnused()

    @Query("SELECT EXISTS(SELECT 1 FROM uploads WHERE sha256 = :sha256)")
    fun observePending(sha256: String): Flow<Boolean>
}

@Dao
interface OutboxDao {
    @Upsert
    suspend fun upsert(entry: OutboxEntry)

    @Upsert
    suspend fun upsertAll(entries: List<OutboxEntry>)

    @Query("SELECT * FROM outbox WHERE entity = :entity AND recordId IN (:recordIds) ORDER BY createdAt")
    suspend fun pendingForMany(entity: String, recordIds: List<String>): List<OutboxEntry>

    @Query("DELETE FROM outbox WHERE opId IN (:opIds)")
    suspend fun deleteAll(opIds: List<String>)

    /** Wpisy notatek razem z ich liniami i załącznikami (przed usunięciem tych rekordów z bazy). */
    @Query(
        """
        DELETE FROM outbox WHERE (entity = 'note' AND recordId IN (:noteIds))
            OR (entity = 'block' AND recordId IN (SELECT id FROM blocks WHERE noteId IN (:noteIds)))
            OR (entity = 'attachment' AND recordId IN (SELECT id FROM attachments WHERE noteId IN (:noteIds)))
        """
    )
    suspend fun deleteForNotes(noteIds: List<String>)

    /** Wpis, do którego można jeszcze dokleić kolejną zmianę (nigdy niewysyłany). */
    @Query("SELECT * FROM outbox WHERE entity = :entity AND recordId = :recordId AND inFlight = 0 ORDER BY createdAt DESC LIMIT 1")
    suspend fun pendingFor(entity: String, recordId: String): OutboxEntry?

    @Query("SELECT * FROM outbox WHERE entity = :entity AND recordId = :recordId ORDER BY createdAt")
    suspend fun allPendingFor(entity: String, recordId: String): List<OutboxEntry>

    @Query("SELECT * FROM outbox ORDER BY createdAt LIMIT :limit")
    suspend fun nextBatch(limit: Int): List<OutboxEntry>

    @Query("UPDATE outbox SET inFlight = 1 WHERE opId IN (:opIds)")
    suspend fun markInFlight(opIds: List<String>)

    @Query("UPDATE outbox SET baseVersion = :baseVersion WHERE entity = :entity AND recordId = :recordId")
    suspend fun rebase(entity: String, recordId: String, baseVersion: Long)

    @Query("DELETE FROM outbox WHERE opId = :opId")
    suspend fun delete(opId: String)

    @Query("DELETE FROM outbox WHERE entity = :entity AND recordId = :recordId")
    suspend fun deleteFor(entity: String, recordId: String)

    @Query("SELECT COUNT(*) FROM outbox")
    fun observeCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM outbox")
    suspend fun count(): Int

    @Query("SELECT COALESCE(MAX(createdAt), 0) FROM outbox")
    suspend fun maxCreatedAt(): Long
}

@Dao
interface MetaDao {
    @Query("SELECT value FROM sync_meta WHERE `key` = :key")
    suspend fun get(key: String): String?

    @Upsert
    suspend fun put(meta: SyncMeta)
}

@Database(
    entities = [
        NotebookRecord::class, NotebookMemberRecord::class, NoteRecord::class, BlockRecord::class,
        SearchEntry::class, TagRecord::class, NoteTagRecord::class, AttachmentRecord::class, NoteMemberRecord::class,
        OutboxEntry::class, SyncMeta::class, PendingUpload::class,
    ],
    version = 5,
    exportSchema = true,
    // 0.2: tabela uploads (pliki czekające na wysyłkę); 0.4: tytuł notatki (notes.title);
    // 0.9.15: tabela note_members (udostępnianie pojedynczych notatek)
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4),
        AutoMigration(from = 4, to = 5)],
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun notebooks(): NotebookDao
    abstract fun members(): MemberDao
    abstract fun noteMembers(): NoteMemberDao
    abstract fun notes(): NoteDao
    abstract fun blocks(): BlockDao
    abstract fun search(): SearchDao
    abstract fun tags(): TagDao
    abstract fun noteTags(): NoteTagDao
    abstract fun attachments(): AttachmentDao
    abstract fun outbox(): OutboxDao
    abstract fun meta(): MetaDao
    abstract fun uploads(): UploadDao

    companion object {
        fun create(context: Context, name: String? = "mindspen.db"): AppDatabase {
            val builder = if (name == null) {
                Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            } else {
                Room.databaseBuilder(context, AppDatabase::class.java, name)
            }
            return builder.build()
        }
    }
}

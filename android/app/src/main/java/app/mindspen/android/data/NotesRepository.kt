package app.mindspen.android.data

import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.text.Collator
import java.time.Instant
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import app.mindspen.android.core.AppJson
import app.mindspen.android.core.BlockShortcuts
import app.mindspen.android.core.FractionalIndex
import app.mindspen.android.core.Ids
import app.mindspen.android.core.TextFold

/** Moja rola w notatniku (api/README.md, rozdział 5). */
enum class Role { OWNER, EDITOR, VIEWER }

/** Notatnik na liście, z moją rolą i informacją, czy jest udostępniony innym. */
data class NotebookItem(
    val notebook: NotebookRecord,
    val name: String,
    val role: Role,
    val shared: Boolean,
    /** Dotarł już na serwer (dopiero wtedy da się go udostępnić). */
    val synced: Boolean,
) {
    val isInbox get() = notebook.kind == "inbox"
    val canEdit get() = role != Role.VIEWER
}

/** Co wolno mi zrobić z notatką: suma roli w notatniku i dostępu do samej notatki. */
data class NoteAccess(
    /** Zmieniać treść i tytuł. */
    val edit: Boolean = false,
    /** Przenosić, przypinać, wyrzucać do kosza (tylko przez notatnik). */
    val manage: Boolean = false,
    /** Udostępniać (właściciel notatnika). */
    val share: Boolean = false,
    /** Komu udostępniono samą notatkę. */
    val sharedWith: List<String> = emptyList(),
    /** Kto udostępnił ją mnie. */
    val sharedBy: String? = null,
    /** Widzę ją tylko dlatego, że ktoś mi ją udostępnił — jej notatnika nie znam. */
    val sharedWithMe: Boolean = false,
)

/** Co pokazuje lista: wszystkie notatki, udostępnione mi pojedynczo, jeden notatnik albo kosz. */
sealed interface NoteFilter {
    data object All : NoteFilter
    data object Shared : NoteFilter
    data class Notebook(val id: String) : NoteFilter
    data object Trash : NoteFilter
}

/** Notatka z importu (Evernote albo plik .mindspen). */
data class ImportedNote(
    val notebookId: String, val title: String?, val pinned: Boolean, val createdAt: Instant?, val editedAt: Instant?,
    val tags: List<String>, val blocks: List<ImportedBlock>,
)

/** Linia notatki z importu; [file] — załącznik (plik już zapisany w telefonie i dodany do wysyłki). */
data class ImportedBlock(
    val type: String, val text: String = "", val marks: List<Mark> = emptyList(), val level: Int? = null, val indent: Int = 0,
    val checked: Boolean = false, val language: String? = null,
    /** Numer grupy w notatce: sąsiednie linie z tym samym numerem to jeden przesuwany blok. */
    val group: Long? = null,
    /** Kopia konfliktowa: numer linii (od 0), której dotyczy. */
    val conflictOf: Int? = null,
    val file: ImportedFile? = null,
)

/** Operacje na notatkach dla interfejsu. Każda zmiana zapisuje się lokalnie i trafia do outboxa. */
class NotesRepository(
    private val store: LocalStore,
    private val inboxNotebookId: () -> String?,
    private val userId: () -> String? = { null },
    private val onChange: () -> Unit,
) {
    private val db = store.db

    fun observeNotes(query: String, filter: NoteFilter = NoteFilter.All): Flow<List<NoteListItem>> {
        val words = searchWords(query)
        val me = userId().orEmpty()
        return when (filter) {
            NoteFilter.Trash ->
                if (words.isEmpty()) db.notes().observeTrash(me) else db.notes().observeSearch(noteSearchQuery(words, me, trash = true))
            NoteFilter.Shared ->
                if (words.isEmpty()) db.notes().observeSharedWithMe(me) else db.notes().observeSearch(noteSearchQuery(words, me, sharedWithMe = true))
            else -> {
                val notebookId = (filter as? NoteFilter.Notebook)?.id
                val list = if (words.isEmpty()) db.notes().observeList(me, notebookId)
                else db.notes().observeSearch(noteSearchQuery(words, me, notebookId))
                // W jednym notatniku jego nazwa przy każdej notatce nic nie mówi
                if (notebookId == null) list else list.map { items -> items.map { it.copy(notebookName = null) } }
            }
        }
    }

    // ------------------------------------------------------------------ notatniki

    /** Notatniki: Skrzynka pierwsza, potem alfabetycznie, z moją rolą. */
    fun observeNotebooks(): Flow<List<NotebookItem>> =
        combine(db.notebooks().observeAll(), db.members().observeAll()) { notebooks, members ->
            val me = userId()
            val collator = Collator.getInstance(Locale.forLanguageTag("pl-PL"))
            notebooks.map { nb ->
                val inNotebook = members.filter { it.notebookId == nb.id }
                val mine = inNotebook.firstOrNull { it.userId == me }?.role
                val role = when {
                    nb.kind == "inbox" || nb.ownerId == me -> Role.OWNER
                    mine == "owner" -> Role.OWNER
                    mine == "editor" -> Role.EDITOR
                    else -> Role.VIEWER
                }
                NotebookItem(nb, if (nb.kind == "inbox") "Skrzynka" else nb.name, role, inNotebook.size > 1, nb.version > 0)
            }.sortedWith(compareBy<NotebookItem> { !it.isInbox }.thenComparator { a, b -> collator.compare(a.name, b.name) })
        }

    /** Czy ktoś udostępnił mi pojedyncze notatki (widok „Udostępnione mi”). */
    fun observeAnySharedWithMe(): Flow<Boolean> = db.notes().observeAnySharedWithMe(userId().orEmpty())

    fun observeAccess(noteId: String): Flow<NoteAccess> =
        combine(db.notes().observe(noteId), observeNotebooks(), db.noteMembers().observeForNote(noteId)) { note, notebooks, members ->
            val role = notebooks.firstOrNull { it.notebook.id == note?.notebookId }?.role
            val mine = members.firstOrNull { it.userId == userId() }
            val manage = role == Role.OWNER || role == Role.EDITOR
            NoteAccess(
                edit = manage || mine?.role == "editor", manage = manage, share = role == Role.OWNER,
                sharedWith = members.map { it.displayName }, sharedBy = mine?.ownerName,
                sharedWithMe = role == null && mine != null,
            )
        }

    /** Notatka tylko do czytania: nie mam prawa jej zmieniać albo jest w koszu. */
    fun observeReadOnly(noteId: String): Flow<Boolean> =
        combine(db.notes().observe(noteId), observeAccess(noteId)) { note, access -> note == null || note.trashedAt != null || !access.edit }

    suspend fun createNotebook(name: String, icon: String? = null): String {
        val id = Ids.v7()
        // ownerId ustawia serwer (nie ma go w łatce) — lokalnie potrzebny od razu, żeby znać swoją rolę
        store.create("notebook", obj("id" to id, "kind" to "regular", "name" to name.trim(), "icon" to icon,
            "ownerId" to (userId() ?: "")))
        onChange()
        return id
    }

    suspend fun renameNotebook(id: String, name: String) {
        store.update("notebook", id, obj("name" to name.trim()))
        onChange()
    }

    suspend fun deleteNotebook(id: String, trashNotes: Boolean = false) = deleteNotebooks(listOf(id), trashNotes)

    /**
     * Usuwa notatniki. Serwer pozwala usunąć tylko pusty notatnik, więc najpierw przenosimy ich notatki
     * (także z kosza) do Skrzynki, a usunięcia idą osobnymi, ostatnimi wpisami w kolejce. [trashNotes] — notatki
     * trafiają przy tym do kosza; te, które już w nim były, zachowują swoją datę usunięcia.
     */
    suspend fun deleteNotebooks(ids: List<String>, trashNotes: Boolean = false) {
        val inbox = inboxNotebookId() ?: return
        val deleted = ids - inbox
        db.withTransaction {
            val (toTrash, toMove) = deleted.flatMap { db.notes().inNotebook(it) }.partition { trashNotes && it.trashedAt == null }
            store.updateNotes(toTrash.map { it.id }, obj("notebookId" to inbox, "trashedAt" to store.now()))
            store.updateNotes(toMove.map { it.id }, obj("notebookId" to inbox))
            for (id in deleted) {
                val notebook = db.notebooks().get(id)
                if (notebook?.version == 0L) store.delete("notebook", id) // nigdy nie trafił na serwer
                else store.update("notebook", id, obj("deleted" to true), separate = true)
            }
        }
        onChange()
    }

    /** Ile notatek jest w notatnikach — także w koszu; pustych notatników nie ma w wyniku. */
    suspend fun notebookNoteCounts(): Map<String, Int> = db.notes().countsByNotebook().associate { it.notebookId to it.notes }

    suspend fun moveNote(noteId: String, notebookId: String) {
        // Notatnika nie ma jeszcze na serwerze: przeniesienie idzie osobnym wpisem, za jego utworzeniem. Doklejone do
        // wcześniejszej zmiany tej notatki dotarłoby przed notatnikiem i serwer by je odrzucił.
        val unsent = db.notebooks().get(notebookId)?.version == 0L
        store.update("note", noteId, obj("notebookId" to notebookId), separate = unsent)
        onChange()
    }

    /** Tworzy notatnik i od razu przenosi do niego notatkę; zwraca id notatnika. */
    suspend fun moveToNewNotebook(noteId: String, name: String): String {
        val id = db.withTransaction { createNotebook(name).also { moveNote(noteId, it) } }
        onChange()
        return id
    }

    /** Trwałe usunięcie — tylko notatki z kosza (serwer usuwa też jej bloki i załączniki). */
    suspend fun deleteForever(noteId: String) {
        val note = db.notes().get(noteId) ?: return
        if (note.trashedAt == null) return
        store.update("note", noteId, obj("deleted" to true))
        onChange()
    }

    /** Opróżnia kosz (notatki, które wolno mi zmieniać); [olderThanDays] — tylko starsze niż tyle dni. */
    suspend fun emptyTrash(olderThanDays: Int? = null): Int {
        val limit = olderThanDays?.let { java.time.Instant.now().minus(java.time.Duration.ofDays(it.toLong())).toString() }
        val editable = editableNotebooks()
        val old = db.notes().trashed().filter { it.notebookId in editable && (limit == null || it.trashedAt!! < limit) }
        if (old.isEmpty()) return 0
        store.updateNotes(old.map { it.id }, obj("deleted" to true))
        onChange()
        return old.size
    }

    fun observeBlocks(noteId: String): Flow<List<BlockRecord>> = db.blocks().observeForNote(noteId)

    suspend fun blocks(noteId: String): List<BlockRecord> = db.blocks().forNote(noteId)

    suspend fun note(noteId: String): NoteRecord? = db.notes().get(noteId)

    fun observeNote(noteId: String): Flow<NoteRecord?> = db.notes().observe(noteId)

    /** Nowa notatka (domyślnie w Skrzynce); każda linia tekstu to osobny blok (skróty Markdown działają). */
    suspend fun createNote(text: String = "", notebookId: String? = inboxNotebookId()): String {
        notebookId ?: error("Brak zalogowanego użytkownika")
        val noteId = Ids.v7()
        store.create("note", obj("id" to noteId, "notebookId" to notebookId, "editedAt" to store.now()))
        var position: String? = null
        val lines = text.replace("\r\n", "\n").trimEnd().split("\n").ifEmpty { listOf("") }
        for (line in lines) {
            position = FractionalIndex.keyBetween(position, null)
            val shortcut = BlockShortcuts.detect(line)
            store.create(
                "block",
                obj(
                    "id" to Ids.v7(), "noteId" to noteId, "position" to position,
                    "type" to (shortcut?.type ?: "paragraph"), "level" to shortcut?.level,
                    "text" to (shortcut?.text ?: line), "marks" to JsonArray(emptyList()),
                ),
            )
        }
        onChange()
        return noteId
    }

    /** Szybki zapis: pusty tekst niczego nie tworzy. */
    suspend fun quickCapture(text: String): String? = if (text.isBlank()) null else createNote(text)

    suspend fun updateBlock(noteId: String, blockId: String, patch: JsonObject) {
        store.update("block", blockId, patch)
        touch(noteId)
    }

    suspend fun updateText(noteId: String, blockId: String, text: String, marks: List<Mark>) =
        updateBlock(noteId, blockId, obj("text" to text, "marks" to AppJson.encodeToJsonElement(marks)))

    /** Wstawia blok za [afterBlockId] (null = na początku notatki). */
    suspend fun insertBlockAfter(
        noteId: String, afterBlockId: String?, type: String, text: String, marks: List<Mark> = emptyList(),
        level: Int? = null, indent: Int = 0, id: String = Ids.v7(), attachmentId: String? = null, checked: Boolean = false,
        groupId: String? = null,
    ): BlockRecord {
        val blocks = db.blocks().forNote(noteId)
        val index = blocks.indexOfFirst { it.id == afterBlockId }
        val before = if (index >= 0) blocks[index].position else null
        val after = blocks.getOrNull(index + 1)?.position
        val position = if (before != null && after != null && before >= after) {
            FractionalIndex.keyBetween(before, null) // remis pozycji (np. dwa urządzenia offline)
        } else {
            FractionalIndex.keyBetween(before, after)
        }
        val created = store.create(
            "block",
            obj(
                "id" to id, "noteId" to noteId, "position" to position, "type" to type, "text" to text,
                "marks" to AppJson.encodeToJsonElement(marks), "level" to level, "indent" to indent,
                "attachmentId" to attachmentId, "checked" to checked, "groupId" to groupId,
            ),
        )
        touch(noteId)
        return RecordCodec.decode("block", created) as BlockRecord
    }

    /** Nowy załącznik (zdjęcie albo plik) jako blok za [afterBlockId]. Plik musi być już zaimportowany. */
    suspend fun addAttachment(
        noteId: String, afterBlockId: String?, file: ImportedFile, blockId: String = Ids.v7(), attachmentId: String = Ids.v7(),
    ) {
        store.db.withTransaction {
            store.create(
                "attachment",
                obj(
                    "id" to attachmentId, "noteId" to noteId, "sha256" to file.sha256, "mimeType" to file.mimeType,
                    "fileName" to file.fileName, "size" to file.size, "width" to file.width, "height" to file.height,
                    "thumbnailSha256" to file.thumbnailSha256,
                ),
            )
            insertBlockAfter(noteId, afterBlockId, if (file.isImage) "image" else "file", "", id = blockId,
                attachmentId = attachmentId)
        }
    }

    /** Usuwa blok zdjęcia/pliku razem z rekordem załącznika (bajty serwer usunie sam, gdy nikt ich nie używa). */
    suspend fun deleteAttachmentBlock(noteId: String, blockId: String) {
        store.db.withTransaction {
            val block = db.blocks().get(blockId)
            deleteBlock(noteId, blockId)
            block?.attachmentId?.let { store.update("attachment", it, obj("deleted" to true)) }
        }
    }

    fun observeAttachment(id: String): Flow<AttachmentRecord?> = db.attachments().observe(id)

    fun observeUploadPending(sha256: String): Flow<Boolean> = db.uploads().observePending(sha256)

    /** Szybki zapis z załącznikami (Udostępnij zdjęcie/plik): tekst + pliki w nowej notatce w Skrzynce. */
    suspend fun quickCapture(text: String, files: List<ImportedFile>): String? {
        if (text.isBlank() && files.isEmpty()) return null
        val noteId = createNote(text)
        var after = db.blocks().forNote(noteId).lastOrNull()?.takeIf { it.text.isNotBlank() }?.id
        // Pusta notatka (same pliki) ma jeden pusty akapit — pliki idą przed nim
        for (f in files) {
            val blockId = Ids.v7()
            addAttachment(noteId, after, f, blockId)
            after = blockId
        }
        onChange()
        return noteId
    }

    /** Przenosi blok za [afterBlockId] (null = na początek notatki) — nowa pozycja między sąsiadami. */
    suspend fun moveBlock(noteId: String, blockId: String, afterBlockId: String?) {
        val blocks = db.blocks().forNote(noteId).filter { it.id != blockId }
        val index = if (afterBlockId == null) -1 else blocks.indexOfFirst { it.id == afterBlockId }
        if (afterBlockId != null && index < 0) return
        val before = blocks.getOrNull(index)?.position
        val after = blocks.getOrNull(index + 1)?.position
        val position = if (before != null && after != null && before >= after) FractionalIndex.keyBetween(before, null)
        else FractionalIndex.keyBetween(before, after)
        updateBlock(noteId, blockId, obj("position" to position))
    }

    suspend fun deleteBlock(noteId: String, blockId: String) {
        store.update("block", blockId, obj("deleted" to true))
        touch(noteId)
    }

    /** Własny tytuł notatki; pusty = znowu pierwsza linijka (null w kontrakcie). */
    suspend fun setTitle(noteId: String, title: String?) {
        val value = title?.replace(Regex("\\s+"), " ")?.trim()?.take(200)?.ifEmpty { null }
        val before = db.notes().get(noteId) ?: return
        if (before.title == value) return
        store.db.withTransaction {
            store.update("note", noteId, obj("title" to value))
            touch(noteId)
        }
    }

    suspend fun setPinned(noteId: String, pinned: Boolean) {
        store.update("note", noteId, obj("pinned" to pinned))
        onChange()
    }

    suspend fun moveToTrash(noteId: String) {
        store.update("note", noteId, obj("trashedAt" to store.now()))
        onChange()
    }

    /** Wiele notatek naraz do kosza; pomija te, których nie wolno mi zmieniać (cudzy notatnik tylko do czytania). */
    suspend fun moveManyToTrash(noteIds: List<String>): Int {
        val editable = editableNotebooks()
        val ids = noteIds.chunked(LocalStore.CHUNK).flatMap { db.notes().getAll(it) }
            .filter { !it.deleted && it.trashedAt == null && it.notebookId in editable }.map { it.id }
        if (ids.isEmpty()) return 0
        store.updateNotes(ids, obj("trashedAt" to store.now()))
        onChange()
        return ids.size
    }

    /** Notatniki, w których wolno mi zmieniać notatki. Skrzynka jest zawsze moja — także zanim jej rekord dotrze z serwera. */
    private suspend fun editableNotebooks(): Set<String> =
        observeNotebooks().first().filter { it.canEdit }.map { it.notebook.id }.toSet() + listOfNotNull(inboxNotebookId())

    suspend fun restoreFromTrash(noteId: String) {
        store.update("note", noteId, obj("trashedAt" to null))
        onChange()
    }

    /** Pusta, jeszcze niewysłana notatka znika bez śladu (np. ktoś otworzył „+” i się rozmyślił). */
    suspend fun discardIfEmpty(noteId: String) {
        val note = db.notes().get(noteId) ?: return
        if (note.version == 0L && db.blocks().forNote(noteId).all { it.text.isBlank() && it.type !in NON_TEXT }) {
            store.deleteNoteLocally(noteId)
        }
    }

    /**
     * Paczka zaimportowanych notatek jednym zapisem zbiorczym: notatki z oryginalnymi datami, linie, załączniki i tagi
     * (istniejące o tej samej nazwie są używane ponownie). Nie uruchamia synchronizacji — po imporcie wywołaj [changed].
     */
    suspend fun importNotes(notes: List<ImportedNote>) = db.withTransaction {
        val me = userId() ?: ""
        val now = store.now()
        val items = mutableListOf<Pair<String, JsonObject>>()
        val tags = db.tags().all().associate { it.name.lowercase() to it.id }.toMutableMap()
        for (note in notes) {
            val id = Ids.v7()
            val createdAt = note.createdAt?.toString() ?: now
            items += "note" to obj("id" to id, "notebookId" to note.notebookId, "title" to note.title, "pinned" to note.pinned,
                "createdAt" to createdAt, "editedAt" to (note.editedAt?.toString() ?: createdAt))
            val lines = note.blocks.ifEmpty { listOf(ImportedBlock("paragraph")) }
            val lineIds = lines.map { Ids.v7() }
            val groups = mutableMapOf<Long, String>()
            var position: String? = null
            lines.forEachIndexed { i, b ->
                position = FractionalIndex.keyBetween(position, null)
                val attachmentId = b.file?.let { Ids.v7() }
                b.file?.let { f ->
                    items += "attachment" to obj("id" to attachmentId, "noteId" to id, "sha256" to f.sha256, "mimeType" to f.mimeType,
                        "fileName" to f.fileName, "size" to f.size, "width" to f.width, "height" to f.height,
                        "thumbnailSha256" to f.thumbnailSha256, "createdAt" to createdAt)
                }
                items += "block" to obj(
                    "id" to lineIds[i], "noteId" to id, "position" to position, "createdAt" to createdAt,
                    "type" to (b.file?.let { if (it.isImage) "image" else "file" } ?: b.type), "text" to b.text,
                    "marks" to AppJson.encodeToJsonElement(b.marks), "level" to b.level, "indent" to b.indent, "checked" to b.checked,
                    "language" to b.language, "attachmentId" to attachmentId,
                    "groupId" to b.group?.let { groups.getOrPut(it) { Ids.v7() } }, "conflictOf" to b.conflictOf?.let(lineIds::getOrNull),
                )
            }
            for (name in note.tags.map { it.trim().take(100) }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }) {
                val tagId = tags.getOrPut(name.lowercase()) {
                    // ownerId ustawia serwer — lokalnie potrzebny od razu (jak przy notatniku)
                    Ids.v7().also { items += "tag" to obj("id" to it, "ownerId" to me, "name" to name) }
                }
                items += "noteTag" to obj("id" to Ids.noteTag(id, tagId), "ownerId" to me, "noteId" to id, "tagId" to tagId)
            }
        }
        store.createMany(items)
    }

    /** Daje znać, że dane się zmieniły (uruchamia synchronizację) — np. po zakończeniu importu. */
    fun changed() = onChange()

    private suspend fun touch(noteId: String) {
        store.update("note", noteId, obj("editedAt" to store.now()))
        onChange()
    }

    companion object {
        /** Notatki dłużej w koszu klient usuwa na zawsze (api/README.md, rozdział 3). */
        const val TRASH_DAYS = 30

        /** Bloki bez tekstu do edycji: kreska, zdjęcie, plik. */
        val NON_TEXT = setOf("divider", "image", "file")

        /** Więcej słów w wyszukiwaniu nie zawęża już sensownie wyników (np. wklejony cały akapit). */
        private const val MAX_SEARCH_WORDS = 50

        /** Słowa z pola wyszukiwania, ujednolicone jak w indeksie („Żółty ser” → „zolty”, „ser”). */
        fun searchWords(query: String): List<String> =
            TextFold.fold(query).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }.distinct().take(MAX_SEARCH_WORDS)

        fun obj(vararg pairs: Pair<String, Any?>): JsonObject = JsonObject(pairs.associate { (k, v) -> k to json(v) })

        private fun json(v: Any?): JsonElement = when (v) {
            null -> JsonNull
            is JsonElement -> v
            is String -> JsonPrimitive(v)
            is Number -> JsonPrimitive(v)
            is Boolean -> JsonPrimitive(v)
            else -> error("Nieobsługiwany typ: $v")
        }
    }
}

package app.mindspen.android.data

import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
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

/** Operacje na notatkach dla interfejsu. Każda zmiana zapisuje się lokalnie i trafia do outboxa. */
class NotesRepository(
    private val store: LocalStore,
    private val inboxNotebookId: () -> String?,
    private val onChange: () -> Unit,
) {
    private val db = store.db

    fun observeNotes(query: String): Flow<List<NoteListItem>> {
        val fts = ftsQuery(query)
        return if (fts == null) db.notes().observeList() else db.notes().observeSearch(fts)
    }

    fun observeBlocks(noteId: String): Flow<List<BlockRecord>> = db.blocks().observeForNote(noteId)

    suspend fun blocks(noteId: String): List<BlockRecord> = db.blocks().forNote(noteId)

    suspend fun note(noteId: String): NoteRecord? = db.notes().get(noteId)

    /** Nowa notatka w Skrzynce; każda linia tekstu to osobny blok (skróty Markdown działają). */
    suspend fun createNote(text: String = ""): String {
        val notebookId = inboxNotebookId() ?: error("Brak zalogowanego użytkownika")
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
        level: Int? = null, indent: Int = 0, id: String = Ids.v7(), attachmentId: String? = null,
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
                "attachmentId" to attachmentId,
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

    suspend fun deleteBlock(noteId: String, blockId: String) {
        store.update("block", blockId, obj("deleted" to true))
        touch(noteId)
    }

    suspend fun setPinned(noteId: String, pinned: Boolean) {
        store.update("note", noteId, obj("pinned" to pinned))
        onChange()
    }

    suspend fun moveToTrash(noteId: String) {
        store.update("note", noteId, obj("trashedAt" to store.now()))
        onChange()
    }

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

    private suspend fun touch(noteId: String) {
        store.update("note", noteId, obj("editedAt" to store.now()))
        onChange()
    }

    companion object {
        /** Bloki bez tekstu do edycji: kreska, zdjęcie, plik. */
        val NON_TEXT = setOf("divider", "image", "file")

        /** Zapytanie FTS: każde słowo jako prefiks („zak mle” → „zak* mle*”). */
        fun ftsQuery(query: String): String? {
            val words = TextFold.fold(query).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }
            return if (words.isEmpty()) null else words.joinToString(" ") { "$it*" }
        }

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

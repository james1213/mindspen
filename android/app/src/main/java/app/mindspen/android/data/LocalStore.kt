package app.mindspen.android.data

import androidx.room.withTransaction
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import app.mindspen.android.core.AppJson
import app.mindspen.android.core.Ids
import app.mindspen.android.core.TextFold
import app.mindspen.android.sync.SyncEngine
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

/** Nakłada łatkę na rekord: pola z łatki zastępują pola rekordu. */
fun JsonObject.applyPatch(patch: JsonObject): JsonObject = JsonObject(this + patch)

/**
 * Lokalny magazyn rekordów: odczyt/zapis dowolnej encji jako JSON oraz zapis zmian użytkownika
 * razem z kolejką wychodzącą (outbox) — api/README.md, rozdział 6.3.
 */
class LocalStore(
    val db: AppDatabase,
    private val clock: Clock = Clock.systemUTC(),
    private val userId: () -> String,
) {
    companion object {
        /** Ile identyfikatorów naraz w jednym zapytaniu (starsze SQLite przyjmuje najwyżej 999 parametrów). */
        const val CHUNK = 300

        private val TABLES = listOf(
            "notebooks" to "notebook", "members" to "notebookMember", "notes" to "note", "blocks" to "block",
            "tags" to "tag", "note_tags" to "noteTag", "attachments" to "attachment", "note_members" to "noteMember",
        )

        /** Pola dozwolone w łatkach (schematy *Patch w openapi.yaml). */
        val PATCH_FIELDS: Map<String, Set<String>> = mapOf(
            "notebook" to setOf("name", "icon", "createdAt", "deleted"),
            "note" to setOf("notebookId", "title", "pinned", "trashedAt", "editedAt", "createdAt", "deleted"),
            "block" to setOf(
                "noteId", "position", "type", "text", "marks", "level", "indent", "checked", "language",
                "attachmentId", "conflictOf", "groupId", "createdAt", "deleted",
            ),
            "tag" to setOf("name", "createdAt", "deleted"),
            "noteTag" to setOf("noteId", "tagId", "createdAt", "deleted"),
            "attachment" to setOf(
                "noteId", "sha256", "mimeType", "fileName", "size", "width", "height", "thumbnailSha256",
                "createdAt", "deleted",
            ),
        )
    }

    fun now(): String = Instant.now(clock).truncatedTo(ChronoUnit.MILLIS).toString()

    // ------------------------------------------------------------------ dostęp ogólny

    suspend fun get(entity: String, id: String): JsonObject? = when (entity) {
        "notebook" -> db.notebooks().get(id)
        "notebookMember" -> db.members().get(id)
        "note" -> db.notes().get(id)
        "block" -> db.blocks().get(id)
        "tag" -> db.tags().get(id)
        "noteTag" -> db.noteTags().get(id)
        "attachment" -> db.attachments().get(id)
        "noteMember" -> db.noteMembers().get(id)
        else -> null
    }?.let { RecordCodec.encode(entity, it) }

    suspend fun put(json: JsonObject) = putMany(listOf(json))

    /**
     * Zapisuje wiele rekordów naraz (bez outboxa): zbiorczo do każdej tabeli, a indeks wyszukiwania poprawia tylko
     * tam, gdzie zmienił się tekst. Każdy rekord może wystąpić na liście tylko raz.
     */
    suspend fun putMany(records: List<JsonObject>) {
        if (records.isEmpty()) return
        val decoded = records.map { RecordCodec.decode(it["entity"]!!.jsonPrimitive.content, it) }
        db.withTransaction {
            for (chunk in decoded.chunked(CHUNK)) {
                val notes = chunk.filterIsInstance<NoteRecord>()
                val blocks = chunk.filterIsInstance<BlockRecord>()
                val before = mutableMapOf<String, SearchEntry>()
                if (notes.isNotEmpty()) db.notes().getAll(notes.map { it.id }).mapNotNull(::searchEntry).forEach { before[it.blockId] = it }
                if (blocks.isNotEmpty()) db.blocks().getAll(blocks.map { it.id }).mapNotNull(::searchEntry).forEach { before[it.blockId] = it }
                val after = (notes.mapNotNull(::searchEntry) + blocks.mapNotNull(::searchEntry)).associateBy { it.blockId }

                if (notes.isNotEmpty()) db.notes().upsertAll(notes)
                if (blocks.isNotEmpty()) db.blocks().upsertAll(blocks)
                chunk.filterIsInstance<NotebookRecord>().takeIf { it.isNotEmpty() }?.let { db.notebooks().upsertAll(it) }
                chunk.filterIsInstance<NotebookMemberRecord>().takeIf { it.isNotEmpty() }?.let { db.members().upsertAll(it) }
                chunk.filterIsInstance<TagRecord>().takeIf { it.isNotEmpty() }?.let { db.tags().upsertAll(it) }
                chunk.filterIsInstance<NoteTagRecord>().takeIf { it.isNotEmpty() }?.let { db.noteTags().upsertAll(it) }
                chunk.filterIsInstance<AttachmentRecord>().takeIf { it.isNotEmpty() }?.let { db.attachments().upsertAll(it) }
                chunk.filterIsInstance<NoteMemberRecord>().takeIf { it.isNotEmpty() }?.let { db.noteMembers().upsertAll(it) }

                val stale = before.filter { (id, entry) -> after[id] != entry }.keys.toList()
                val fresh = after.filter { (id, entry) -> before[id] != entry }.values.toList()
                if (stale.isNotEmpty()) db.search().deleteBlocks(stale)
                if (fresh.isNotEmpty()) db.search().insertAll(fresh)
            }
        }
    }

    /** Wpis wyszukiwania: własny tytuł notatki (osobny wpis) albo tekst linii; null — nie ma czego szukać. */
    private fun searchEntry(note: NoteRecord): SearchEntry? {
        val title = note.title?.trim().orEmpty()
        return if (note.deleted || title.isEmpty()) null else SearchEntry("title:${note.id}", note.id, TextFold.fold(title))
    }

    private fun searchEntry(block: BlockRecord): SearchEntry? =
        if (block.deleted || block.text.isBlank()) null else SearchEntry(block.id, block.noteId, TextFold.fold(block.text))

    suspend fun delete(entity: String, id: String) {
        when (entity) {
            "notebook" -> db.notebooks().delete(id)
            "notebookMember" -> db.members().delete(id)
            "note" -> {
                db.notes().delete(id)
                db.search().deleteBlocks(listOf("title:$id"))
            }
            "block" -> {
                db.blocks().delete(id)
                db.search().deleteBlocks(listOf(id))
            }
            "tag" -> db.tags().delete(id)
            "noteTag" -> db.noteTags().delete(id)
            "attachment" -> db.attachments().delete(id)
            "noteMember" -> db.noteMembers().delete(id)
        }
        db.outbox().deleteFor(entity, id)
    }

    /** Usuwa notatkę lokalnie razem z blokami i załącznikami (np. po utracie dostępu). */
    suspend fun deleteNoteLocally(noteId: String) = deleteNotesLocally(listOf(noteId))

    private suspend fun deleteNotesLocally(noteIds: List<String>) = db.withTransaction {
        for (ids in noteIds.chunked(CHUNK)) {
            db.outbox().deleteForNotes(ids) // korzysta z tabel poniżej, więc najpierw
            db.search().deleteNotes(ids)
            db.blocks().deleteForNotes(ids)
            db.attachments().deleteForNotes(ids)
            db.noteMembers().deleteForNotes(ids)
            db.notes().deleteAll(ids)
        }
    }

    /** Usuwa lokalnie cały notatnik (np. po usunięciu członkostwa). */
    suspend fun deleteNotebookLocally(notebookId: String) {
        deleteNotesLocally(db.notes().idsInNotebook(notebookId))
        delete("notebook", notebookId)
    }

    /**
     * Zostawia tylko rekordy z niewysłanymi zmianami; reszta — już na serwerze — przyjdzie przy następnej synchronizacji
     * od nowa (kursor wraca na początek).
     */
    suspend fun trimToUnsent() = db.withTransaction {
        db.openHelper.writableDatabase.apply {
            for ((table, entity) in TABLES) {
                execSQL("DELETE FROM $table WHERE id NOT IN (SELECT recordId FROM outbox WHERE entity = ?)", arrayOf(entity))
            }
            execSQL("DELETE FROM search WHERE blockId NOT IN (SELECT id FROM blocks) " +
                "AND blockId NOT IN (SELECT 'title:' || id FROM notes)")
        }
        db.meta().put(SyncMeta(SyncEngine.CURSOR, "0"))
    }

    // ------------------------------------------------------------------ zmiany użytkownika

    /** Tworzy rekord lokalnie i dodaje go do outboxa (baseVersion = 0). */
    suspend fun create(entity: String, fields: JsonObject): JsonObject = db.withTransaction {
        val record = newRecord(entity, fields, now(), userId())
        put(record)
        enqueue(entity, record["id"]!!.jsonPrimitive.content, 0, createPatch(entity, record))
        record
    }

    /**
     * Wiele nowych rekordów naraz (import): zapis zbiorczy do tabel, indeksu wyszukiwania i outboxa w jednej transakcji.
     * Rekordy muszą być nowe (bez wpisów w outboxie), a nadrzędne — przed podrzędnymi.
     */
    suspend fun createMany(items: List<Pair<String, JsonObject>>) = db.withTransaction {
        val now = now()
        val me = userId()
        var order = maxOf(db.outbox().maxCreatedAt() + 1, System.currentTimeMillis() * 1000)
        for (chunk in items.chunked(CHUNK)) {
            val records = chunk.map { (entity, fields) -> newRecord(entity, fields, now, me) }
            putMany(records)
            db.outbox().upsertAll(records.map { r ->
                val entity = r["entity"]!!.jsonPrimitive.content
                OutboxEntry(Ids.v7(Instant.now(clock)), entity, r["id"]!!.jsonPrimitive.content, 0, createPatch(entity, r).toString(),
                    createdAt = order++)
            })
        }
    }

    private fun newRecord(entity: String, fields: JsonObject, now: String, me: String): JsonObject {
        val record = JsonObject(
            mapOf(
                "entity" to JsonPrimitive(entity),
                "version" to JsonPrimitive(0),
                "seq" to JsonPrimitive(0),
                "createdAt" to JsonPrimitive(now),
                "createdBy" to JsonPrimitive(me),
                "updatedAt" to JsonPrimitive(now),
                "updatedBy" to JsonPrimitive(me),
                "deleted" to JsonPrimitive(false),
            ) + fields,
        )
        // Uzupełnienie wartości domyślnych przez model (np. marks = [])
        return RecordCodec.encode(entity, RecordCodec.decode(entity, record))
    }

    private fun createPatch(entity: String, record: JsonObject): JsonObject {
        val allowed = PATCH_FIELDS.getValue(entity) - "deleted"
        return JsonObject(record.filterKeys { it in allowed })
    }

    /**
     * Zmienia rekord lokalnie i scala zmianę z niewysłanym wpisem outboxa tego rekordu.
     * [separate] — osobny wpis na końcu kolejki (gdy kolejność względem innych zmian ma znaczenie,
     * np. usunięcie notatnika dopiero po przeniesieniu jego notatek).
     */
    suspend fun update(entity: String, id: String, patch: JsonObject, separate: Boolean = false): JsonObject? = db.withTransaction {
        val current = get(entity, id) ?: return@withTransaction null
        val changedFields = patch.filter { (k, v) -> current[k] != v }.toMutableMap()
        if (changedFields.isEmpty()) return@withTransaction current
        // Kontrakt: `text` i `marks` zawsze razem, jeśli zmieniło się którekolwiek z nich
        if (entity == "block" && ("text" in changedFields || "marks" in changedFields)) {
            changedFields["text"] = patch["text"] ?: current["text"] ?: JsonPrimitive("")
            changedFields["marks"] = patch["marks"] ?: current["marks"] ?: JsonArray(emptyList())
        }
        val changed = JsonObject(changedFields)
        val updated = current.applyPatch(changed)
            .applyPatch(JsonObject(mapOf("updatedAt" to JsonPrimitive(now()), "updatedBy" to JsonPrimitive(userId()))))
        put(updated)
        val baseVersion = current["version"]!!.jsonPrimitive.longOrNull ?: 0
        enqueue(entity, id, baseVersion, changed, separate)
        updated
    }

    /**
     * Ta sama zmiana w wielu notatkach (zawartość notatnika, zaznaczone notatki, kosz): wynik jak [update] po kolei,
     * ale z zapisem zbiorczym.
     */
    suspend fun updateNotes(ids: List<String>, patch: JsonObject) = db.withTransaction {
        if (ids.isEmpty()) return@withTransaction
        val outbox = db.outbox()
        val stamp = JsonObject(mapOf("updatedAt" to JsonPrimitive(now()), "updatedBy" to JsonPrimitive(userId())))
        var order = maxOf(outbox.maxCreatedAt() + 1, System.currentTimeMillis() * 1000)
        for (chunk in ids.chunked(CHUNK)) {
            val pending = outbox.pendingForMany("note", chunk).filter { !it.inFlight }.associateBy { it.recordId }
            val updated = mutableListOf<JsonObject>()
            val entries = mutableListOf<OutboxEntry>()
            for (note in db.notes().getAll(chunk)) {
                val current = RecordCodec.encode("note", note)
                val changed = JsonObject(patch.filter { (k, v) -> current[k] != v })
                if (changed.isEmpty()) continue
                updated += current.applyPatch(changed).applyPatch(stamp)
                val entry = pending[note.id]
                entries += if (entry != null) {
                    entry.copy(patch = AppJson.parseToJsonElement(entry.patch).jsonObject.applyPatch(changed).toString())
                } else {
                    OutboxEntry(Ids.v7(Instant.now(clock)), "note", note.id, note.version, changed.toString(), createdAt = order++)
                }
            }
            putMany(updated)
            outbox.upsertAll(entries)
        }
    }

    /**
     * Ponowne utworzenie rekordu odrzuconego przez serwer (np. w notatniku bez uprawnień):
     * nakłada [overrides] i wysyła całość jeszcze raz jako nowy rekord.
     */
    suspend fun requeueCreate(entity: String, id: String, overrides: JsonObject): Boolean = db.withTransaction {
        val current = get(entity, id) ?: return@withTransaction false
        val updated = current.applyPatch(overrides)
            .applyPatch(JsonObject(mapOf("version" to JsonPrimitive(0), "seq" to JsonPrimitive(0))))
        put(updated)
        db.outbox().deleteFor(entity, id)
        val allowed = PATCH_FIELDS.getValue(entity) - "deleted"
        enqueue(entity, id, 0, JsonObject(updated.filterKeys { it in allowed }))
        true
    }

    private suspend fun enqueue(entity: String, recordId: String, baseVersion: Long, patch: JsonObject, separate: Boolean = false) {
        val outbox = db.outbox()
        val pending = if (separate) null else outbox.pendingFor(entity, recordId)
        if (pending != null) {
            val merged = AppJson.parseToJsonElement(pending.patch).jsonObject.applyPatch(patch)
            outbox.upsert(pending.copy(patch = merged.toString()))
        } else {
            outbox.upsert(
                OutboxEntry(
                    opId = Ids.v7(Instant.now(clock)),
                    entity = entity,
                    recordId = recordId,
                    baseVersion = baseVersion,
                    patch = patch.toString(),
                    // Kolejność FIFO odporna na restart: zawsze większe niż ostatni wpis
                    createdAt = maxOf(outbox.maxCreatedAt() + 1, System.currentTimeMillis() * 1000),
                ),
            )
        }
    }
}

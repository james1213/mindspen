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
        else -> null
    }?.let { RecordCodec.encode(entity, it) }

    suspend fun put(json: JsonObject) {
        val entity = json["entity"]!!.jsonPrimitive.content
        when (val r = RecordCodec.decode(entity, json)) {
            is NotebookRecord -> db.notebooks().upsert(r)
            is NotebookMemberRecord -> db.members().upsert(r)
            is NoteRecord -> {
                db.notes().upsert(r)
                // Własny tytuł też jest w wyszukiwaniu (osobny wpis indeksu dla notatki)
                db.search().deleteBlock("title:${r.id}")
                val title = r.title?.trim().orEmpty()
                if (!r.deleted && title.isNotEmpty()) db.search().insert(SearchEntry("title:${r.id}", r.id, TextFold.fold(title)))
            }
            is BlockRecord -> {
                db.blocks().upsert(r)
                db.search().deleteBlock(r.id)
                if (!r.deleted && r.text.isNotBlank()) db.search().insert(SearchEntry(r.id, r.noteId, TextFold.fold(r.text)))
            }
            is TagRecord -> db.tags().upsert(r)
            is NoteTagRecord -> db.noteTags().upsert(r)
            is AttachmentRecord -> db.attachments().upsert(r)
        }
    }

    suspend fun delete(entity: String, id: String) {
        when (entity) {
            "notebook" -> db.notebooks().delete(id)
            "notebookMember" -> db.members().delete(id)
            "note" -> {
                db.notes().delete(id)
                db.search().deleteBlock("title:$id")
            }
            "block" -> {
                db.blocks().delete(id)
                db.search().deleteBlock(id)
            }
            "tag" -> db.tags().delete(id)
            "noteTag" -> db.noteTags().delete(id)
            "attachment" -> db.attachments().delete(id)
        }
        db.outbox().deleteFor(entity, id)
    }

    /** Usuwa notatkę lokalnie razem z blokami i załącznikami (np. po utracie dostępu). */
    suspend fun deleteNoteLocally(noteId: String) {
        db.blocks().idsForNote(noteId).forEach { delete("block", it) }
        db.attachments().idsForNote(noteId).forEach { delete("attachment", it) }
        delete("note", noteId)
    }

    /** Usuwa lokalnie cały notatnik (np. po usunięciu członkostwa). */
    suspend fun deleteNotebookLocally(notebookId: String) {
        db.notes().idsInNotebook(notebookId).forEach { deleteNoteLocally(it) }
        delete("notebook", notebookId)
    }

    // ------------------------------------------------------------------ zmiany użytkownika

    /** Tworzy rekord lokalnie i dodaje go do outboxa (baseVersion = 0). */
    suspend fun create(entity: String, fields: JsonObject): JsonObject = db.withTransaction {
        val now = now()
        val me = userId()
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
        val normalized = RecordCodec.encode(entity, RecordCodec.decode(entity, record))
        put(normalized)
        val allowed = PATCH_FIELDS.getValue(entity) - "deleted"
        enqueue(entity, normalized["id"]!!.jsonPrimitive.content, 0, JsonObject(normalized.filterKeys { it in allowed }))
        normalized
    }

    /** Zmienia rekord lokalnie i scala zmianę z niewysłanym wpisem outboxa tego rekordu. */
    /**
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

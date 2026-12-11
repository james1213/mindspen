package app.mindspen.android.sync

import android.util.Log
import androidx.room.withTransaction
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import app.mindspen.android.api.ApiException
import app.mindspen.android.core.AppJson
import app.mindspen.android.core.FractionalIndex
import app.mindspen.android.core.Ids
import app.mindspen.android.data.LocalStore
import app.mindspen.android.data.OutboxEntry
import app.mindspen.android.data.SyncMeta
import app.mindspen.android.data.applyPatch

/** Dostęp do serwera potrzebny synchronizacji (w testach — atrapa). */
interface SyncApi {
    suspend fun push(changes: List<JsonObject>): List<JsonObject>
    suspend fun changes(cursor: Long, notebookId: String?): JsonObject
    /** Czy serwer ma plik i czy wolno nam go czytać (HEAD /blobs/{sha256}). */
    suspend fun hasBlob(sha256: String): Boolean
    suspend fun putBlob(sha256: String, file: java.io.File)
}

enum class SyncStatus { IDLE, SYNCING, OFFLINE }

/**
 * Synchronizacja po stronie klienta — api/README.md, rozdziały 6.1–6.3:
 * wysyłka outboxa (push), pobranie zmian (pull), nakładanie niewysłanych zmian na stan z serwera.
 */
class SyncEngine(
    private val store: LocalStore,
    private val api: SyncApi,
    private val myUserId: () -> String?,
    private val myInbox: () -> String? = { null },
    /** Plik z pamięci telefonu do wysyłki (null = brak). */
    private val localFile: (String) -> java.io.File? = { null },
) {
    private val db = store.db
    private val mutex = Mutex()
    /** Notatki „Odzyskane” utworzone w bieżącej wysyłce. */
    private val rescueNotes = mutableSetOf<String>()
    private val _status = MutableStateFlow(SyncStatus.IDLE)
    val status: StateFlow<SyncStatus> = _status

    suspend fun sync() = mutex.withLock {
        _status.value = SyncStatus.SYNCING
        try {
            push()
            pull()
            if (db.outbox().count() > 0) push() // zmiany zrobione w trakcie pobierania
            _status.value = SyncStatus.IDLE
        } catch (e: Exception) {
            _status.value = SyncStatus.OFFLINE
            throw e
        }
    }

    // ------------------------------------------------------------------ push

    private suspend fun push() {
        rescueNotes.clear()
        while (true) {
            // Pliki przed rekordami: załącznik nie może trafić na serwer przed swoimi bajtami
            uploadPending()
            // Odczyt paczki i oznaczenie „w drodze” w jednej transakcji: zmiana zapisana w międzyczasie
            // nie może dokleić się do wpisu, który już jest wysyłany (zginęłaby po odpowiedzi serwera)
            val batch = db.withTransaction {
                db.outbox().nextBatch(500).also { b -> db.outbox().markInFlight(b.map { it.opId }) }
            }
            if (batch.isEmpty()) return
            val results = try {
                api.push(batch.map(::toChange))
            } catch (e: Exception) {
                db.outbox().resetInFlight()
                throw e
            }
            val rescued = mutableListOf<String>()
            db.withTransaction {
                batch.zip(results).forEach { (entry, result) -> applyResult(entry, result, rescued) }
                if (rescued.isNotEmpty()) createRescueNote(rescued)
            }
        }
    }

    /** Wysyła pliki dodane na tym telefonie (api/README.md, rozdział 7: HEAD, a gdy brak — PUT). */
    suspend fun uploadPending() {
        for (u in db.uploads().all()) {
            val file = localFile(u.sha256)?.takeIf { it.isFile }
            if (file == null) {
                Log.w("Sync", "Brak lokalnej kopii pliku ${u.sha256} — nie da się go wysłać")
            } else if (!api.hasBlob(u.sha256)) {
                try {
                    api.putBlob(u.sha256, file)
                } catch (e: ApiException) {
                    // Plik za duży albo uszkodzony — ponawianie nic nie da; reszta synchronizacji musi iść dalej
                    if (e.status != 413 && e.code != "hash_mismatch") throw e
                    Log.w("Sync", "Serwer nie przyjął pliku ${u.sha256}: ${e.code}")
                }
            }
            db.uploads().delete(u.sha256)
        }
    }

    private fun toChange(e: OutboxEntry) = JsonObject(
        mapOf(
            "opId" to JsonPrimitive(e.opId),
            "entity" to JsonPrimitive(e.entity),
            "id" to JsonPrimitive(e.recordId),
            "baseVersion" to JsonPrimitive(e.baseVersion),
            "patch" to AppJson.parseToJsonElement(e.patch),
        ),
    )

    private suspend fun applyResult(entry: OutboxEntry, result: JsonObject, rescued: MutableList<String>) {
        db.outbox().delete(entry.opId)
        val status = result["status"]!!.jsonPrimitive.content
        val record = result["record"]?.jsonObject
        if (record != null) {
            applyServerRecord(record, rebase = true)
        } else if (status == "rejected") {
            val reason = result["reason"]?.jsonPrimitive?.content
            Log.w("Sync", "Odrzucono ${entry.entity} ${entry.recordId}: $reason")
            if (entry.baseVersion == 0L) rescueRejectedCreate(entry, reason, rescued)
        }
        result["conflictCopy"]?.jsonObject?.let { applyServerRecord(it, rebase = false) }
    }

    /**
     * Nowy rekord odrzucony przez serwer nie może po prostu zniknąć — to czyjś tekst:
     * notatka wraca jako nowa w Skrzynce; blok bez miejsca trafia do notatki „Odzyskane”.
     */
    private suspend fun rescueRejectedCreate(entry: OutboxEntry, reason: String?, rescued: MutableList<String>) {
        val inbox = myInbox()
        val rescuable = reason in setOf("forbidden", "parent_not_found", "parent_deleted")
        when {
            !rescuable || inbox == null -> removeLocal(entry.entity, entry.recordId)
            entry.entity == "note" -> {
                val note = store.get("note", entry.recordId)
                if (note == null || note["notebookId"]?.jsonPrimitive?.content == inbox) {
                    removeLocal("note", entry.recordId) // nawet Skrzynka odrzuca — nie zapętlamy się
                } else {
                    store.requeueCreate("note", entry.recordId, JsonObject(mapOf("notebookId" to JsonPrimitive(inbox))))
                }
            }
            entry.entity == "block" -> {
                val block = store.get("block", entry.recordId)
                val noteId = block?.get("noteId")?.jsonPrimitive?.content
                val noteRequeued = noteId != null && db.outbox().allPendingFor("note", noteId)
                    .any { it.baseVersion == 0L }
                if (noteId != null && noteId in rescueNotes) {
                    // Serwer nie przyjął nawet bloku notatki „Odzyskane” — nie tworzymy kolejnych w nieskończoność
                    store.delete("block", entry.recordId)
                } else if (noteRequeued) {
                    store.requeueCreate("block", entry.recordId, JsonObject(emptyMap()))
                } else {
                    block?.get("text")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }?.let(rescued::add)
                    store.delete("block", entry.recordId)
                }
            }
            else -> removeLocal(entry.entity, entry.recordId)
        }
    }

    private suspend fun createRescueNote(lines: List<String>) {
        val inbox = myInbox() ?: return
        val noteId = Ids.v7()
        rescueNotes += noteId
        val now = store.now()
        store.create("note", JsonObject(mapOf("id" to JsonPrimitive(noteId), "notebookId" to JsonPrimitive(inbox),
            "editedAt" to JsonPrimitive(now))))
        var position: String? = null
        for (text in listOf("Odzyskane — serwer nie przyjął tych zmian") + lines) {
            position = FractionalIndex.keyBetween(position, null)
            store.create("block", JsonObject(mapOf("id" to JsonPrimitive(Ids.v7()), "noteId" to JsonPrimitive(noteId),
                "position" to JsonPrimitive(position), "text" to JsonPrimitive(text))))
        }
    }

    // ------------------------------------------------------------------ pull

    private suspend fun pull() {
        var cursor = db.meta().get(CURSOR)?.toLong() ?: 0L
        val initial = cursor == 0L
        val newMemberships = mutableSetOf<String>()
        while (true) {
            val page = try {
                api.changes(cursor, null)
            } catch (e: ApiException) {
                if (e.status != 410) throw e
                resetLocal() // kursor zbyt stary — synchronizacja od zera
                cursor = 0L
                continue
            }
            db.withTransaction {
                for (r in page["records"]!!.jsonArray) {
                    val rec = r.jsonObject
                    if (!initial && isMyLiveMembership(rec) && db.members().get(rec.id()) == null) {
                        newMemberships += rec["notebookId"]!!.jsonPrimitive.content
                    }
                    applyServerRecord(rec, rebase = false)
                }
                for (rv in page["revoked"]?.jsonArray.orEmpty()) {
                    val o = rv.jsonObject
                    removeLocal(o["entity"]!!.jsonPrimitive.content, o["id"]!!.jsonPrimitive.content)
                }
                cursor = page["cursor"]!!.jsonPrimitive.long
                db.meta().put(SyncMeta(CURSOR, cursor.toString()))
            }
            if (!page["hasMore"]!!.jsonPrimitive.boolean) break
        }
        newMemberships.forEach { backfill(it) }
    }

    /** Nowe członkostwo: pobieramy dotychczasową zawartość udostępnionego notatnika. */
    private suspend fun backfill(notebookId: String) {
        var cursor = 0L
        while (true) {
            val page = api.changes(cursor, notebookId)
            db.withTransaction {
                page["records"]!!.jsonArray.forEach { applyServerRecord(it.jsonObject, rebase = false) }
            }
            cursor = page["cursor"]!!.jsonPrimitive.long
            if (!page["hasMore"]!!.jsonPrimitive.boolean) break
        }
    }

    // ------------------------------------------------------------------ stan lokalny

    /**
     * Zapisuje stan z serwera i nakłada na niego niewysłane zmiany tego rekordu.
     * Po odpowiedzi na push ([rebase] = true) niewysłane zmiany dostają nową wersję bazową;
     * po pull — nie (serwer musi wiedzieć, że powstały na starszej wersji).
     */
    private suspend fun applyServerRecord(record: JsonObject, rebase: Boolean) {
        val entity = record["entity"]!!.jsonPrimitive.content
        val id = record.id()
        if (entity == "notebookMember" && record["userId"]!!.jsonPrimitive.content == myUserId() &&
            record["deleted"]!!.jsonPrimitive.boolean
        ) {
            store.deleteNotebookLocally(record["notebookId"]!!.jsonPrimitive.content)
            store.delete(entity, id)
            return
        }
        val pending = db.outbox().allPendingFor(entity, id)
        val merged = pending.fold(record) { acc, e -> acc.applyPatch(AppJson.parseToJsonElement(e.patch).jsonObject) }
        store.put(merged)
        if (rebase && pending.isNotEmpty()) db.outbox().rebase(entity, id, record["version"]!!.jsonPrimitive.long)
    }

    private suspend fun removeLocal(entity: String, id: String) {
        if (entity == "note") store.deleteNoteLocally(id) else store.delete(entity, id)
    }

    private fun isMyLiveMembership(r: JsonObject) = r["entity"]!!.jsonPrimitive.content == "notebookMember" &&
        r["userId"]!!.jsonPrimitive.content == myUserId() && !r["deleted"]!!.jsonPrimitive.boolean

    private suspend fun resetLocal() = db.withTransaction {
        db.openHelper.writableDatabase.apply {
            for ((table, entity) in TABLES) {
                execSQL("DELETE FROM $table WHERE id NOT IN (SELECT recordId FROM outbox WHERE entity = ?)", arrayOf(entity))
            }
            execSQL("DELETE FROM search WHERE blockId NOT IN (SELECT id FROM blocks)")
        }
        db.meta().put(SyncMeta(CURSOR, "0"))
    }

    private fun JsonObject.id() = this["id"]!!.jsonPrimitive.content

    companion object {
        const val CURSOR = "cursor"
        private val TABLES = listOf(
            "notebooks" to "notebook", "members" to "notebookMember", "notes" to "note", "blocks" to "block",
            "tags" to "tag", "note_tags" to "noteTag", "attachments" to "attachment",
        )
    }
}

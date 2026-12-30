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
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import app.mindspen.android.api.ApiException
import app.mindspen.android.api.SessionExpiredException
import app.mindspen.android.core.AppJson
import app.mindspen.android.core.FractionalIndex
import app.mindspen.android.core.Ids
import app.mindspen.android.data.LocalStore
import app.mindspen.android.data.OutboxEntry
import app.mindspen.android.data.SyncMeta
import app.mindspen.android.data.UserData
import app.mindspen.android.data.applyPatch

/** Dostęp do serwera potrzebny synchronizacji (w testach — atrapa). */
interface SyncApi {
    suspend fun push(changes: List<JsonObject>): List<JsonObject>
    /** [countRemaining] — policz też zmiany pozostałe po tej paczce (starszy serwer pomija `remaining`). */
    suspend fun changes(cursor: Long, notebookId: String?, countRemaining: Boolean = false): JsonObject
    /** Czy serwer ma plik i czy wolno nam go czytać (HEAD /blobs/{sha256}). */
    suspend fun hasBlob(sha256: String): Boolean
    suspend fun putBlob(sha256: String, file: java.io.File)
}

enum class SyncStatus { IDLE, SYNCING, OFFLINE }

enum class SyncPhase { FILES, PUSH, PULL }

/** Postęp synchronizacji: wysyłanie plików, wysyłanie zmian, pobieranie. [total] = null — nieznany (starszy serwer). */
data class SyncProgress(val phase: SyncPhase, val done: Int, val total: Int?)

/**
 * Synchronizacja po stronie klienta — api/README.md, rozdziały 6.1–6.3:
 * wysyłka outboxa (push), pobranie zmian (pull), nakładanie niewysłanych zmian na stan z serwera.
 */
class SyncEngine(
    private val store: LocalStore,
    private val api: SyncApi,
    private val myUserId: () -> String?,
    private val myInbox: () -> String? = { null },
    /** Bieżąca sesja: jej zmiana (wylogowanie, inna osoba) przerywa synchronizację — patrz [checkSession]. */
    private val currentSession: () -> String? = myUserId,
    /** Usunięcie plików po oczyszczeniu bazy sprzed 0.9.10 (patrz [pull]). */
    private val dropFiles: suspend () -> Unit = {},
    /** Plik z pamięci telefonu do wysyłki (null = brak). */
    private val localFile: (String) -> java.io.File? = { null },
) {
    private val db = store.db
    private val mutex = Mutex()
    /** Notatki „Odzyskane” utworzone w bieżącej wysyłce. */
    private val rescueNotes = mutableSetOf<String>()
    private val _status = MutableStateFlow(SyncStatus.IDLE)
    val status: StateFlow<SyncStatus> = _status
    private val _progress = MutableStateFlow<SyncProgress?>(null)
    /** Postęp trwającej synchronizacji; null — nic nie trwa albo jeszcze nie wiadomo, ile tego jest. */
    val progress: StateFlow<SyncProgress?> = _progress

    /** Sesja, w której zaczęła się trwająca synchronizacja. */
    private var syncing: String? = null

    /**
     * Synchronizacja należy do sesji, w której się zaczęła. Spóźniona odpowiedź serwera nie może dopisać notatek
     * poprzedniej osoby po wyczyszczeniu bazy, a jej zmiany nie mogą pójść na konto następnej. Sprawdzamy w transakcji:
     * czyszczenie danych następuje po zakończeniu sesji, więc usunie wszystko, co zapisaliśmy wcześniej.
     */
    private fun checkSession() {
        if (syncing == null || currentSession() != syncing) throw SessionExpiredException()
    }

    private suspend fun <T> tx(block: suspend () -> T): T = db.withTransaction {
        checkSession()
        block()
    }

    suspend fun sync() = mutex.withLock {
        syncing = currentSession()
        checkSession()
        _status.value = SyncStatus.SYNCING
        try {
            push()
            pull()
            if (db.outbox().count() > 0) push() // zmiany zrobione w trakcie pobierania
            _status.value = SyncStatus.IDLE
        } catch (e: Exception) {
            _status.value = SyncStatus.OFFLINE
            throw e
        } finally {
            _progress.value = null
        }
    }

    // ------------------------------------------------------------------ push

    private suspend fun push() {
        rescueNotes.clear()
        var sent = 0
        while (true) {
            // Pliki przed rekordami: załącznik nie może trafić na serwer przed swoimi bajtami
            uploadPending()
            // Odczyt paczki i oznaczenie „wysłane” w jednej transakcji: zmiana zapisana w międzyczasie
            // nie może dokleić się do wpisu, który już jest wysyłany (zginęłaby po odpowiedzi serwera).
            // Po błędzie sieci albo zamknięciu aplikacji oznaczenie zostaje: nie wiadomo, czy serwer zapisał zmianę,
            // więc wpis idzie jeszcze raz bez zmian (ten sam opId — serwer nie powtórzy zmiany), a dalsze pisanie tworzy nowy
            val batch = tx {
                firstPerRecord(db.outbox().nextBatch(500)).also { b -> db.outbox().markInFlight(b.map { it.opId }) }
            }
            if (batch.isEmpty()) return
            // Suma liczona od nowa przy każdej paczce — w trakcie wysyłki mogą dojść kolejne zmiany
            _progress.value = SyncProgress(SyncPhase.PUSH, sent, sent + db.outbox().count())
            checkSession()
            val results = api.push(batch.map(::toChange))
            val rescued = mutableListOf<String>()
            tx {
                applyAccepted(batch.zip(results)).forEach { (entry, result) -> applyResult(entry, result, rescued) }
                if (rescued.isNotEmpty()) createRescueNote(rescued)
            }
            sent += batch.size
        }
    }

    /**
     * Początek kolejki do pierwszego powtórzonego rekordu. Druga zmiana tego samego rekordu musi poczekać na odpowiedź
     * na pierwszą, bo dopiero z niej zna swoją wersję bazową — razem serwer uznałby ją za konflikt z innym urządzeniem.
     */
    private fun firstPerRecord(entries: List<OutboxEntry>): List<OutboxEntry> {
        val seen = mutableSetOf<Pair<String, String>>()
        return entries.takeWhile { seen.add(it.entity to it.recordId) }
    }

    /** Wysyła pliki dodane na tym telefonie (api/README.md, rozdział 7: HEAD, a gdy brak — PUT). */
    suspend fun uploadPending() {
        val uploads = db.uploads().all()
        for ((i, u) in uploads.withIndex()) {
            _progress.value = SyncProgress(SyncPhase.FILES, i, uploads.size)
            val file = localFile(u.sha256)?.takeIf { it.isFile }
            if (file == null) {
                Log.w("Sync", "Brak lokalnej kopii pliku ${u.sha256} — nie da się go wysłać")
            } else if (!hasBlob(u.sha256)) {
                try {
                    api.putBlob(u.sha256, file)
                } catch (e: ApiException) {
                    // Plik za duży albo uszkodzony — ponawianie nic nie da; reszta synchronizacji musi iść dalej
                    if (e.status != 413 && e.code != "hash_mismatch") throw e
                    Log.w("Sync", "Serwer nie przyjął pliku ${u.sha256}: ${e.code}")
                }
            }
            tx { db.uploads().delete(u.sha256) }
        }
    }

    private suspend fun hasBlob(sha256: String): Boolean {
        checkSession()
        return api.hasBlob(sha256)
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

    /**
     * Zwykły przypadek — zmiana przyjęta, rekord bez innych niewysłanych zmian — zapisany zbiorczo.
     * Zwraca pozostałe wyniki (odrzucenia, konflikty, dalsze zmiany tego samego rekordu) w kolejności.
     */
    private suspend fun applyAccepted(results: List<Pair<OutboxEntry, JsonObject>>): List<Pair<OutboxEntry, JsonObject>> {
        val changedSince = pendingKeys(results.map { (e, _) -> e.entity to e.recordId }, except = results.map { it.first.opId }.toSet())
        val (accepted, rest) = results.partition { (e, r) ->
            r["status"]!!.jsonPrimitive.content == "applied" && r["record"] != null && r["conflictCopy"] == null &&
                (e.entity to e.recordId) !in changedSince
        }
        accepted.map { it.first.opId }.chunked(LocalStore.CHUNK).forEach { db.outbox().deleteAll(it) }
        store.putMany(accepted.map { (_, r) -> r["record"]!!.jsonObject })
        return rest
    }

    /** Które z tych rekordów mają niewysłane zmiany (poza wpisami [except]). */
    private suspend fun pendingKeys(records: List<Pair<String, String>>, except: Set<String> = emptySet()): Set<Pair<String, String>> =
        records.groupBy({ it.first }, { it.second }).flatMap { (entity, ids) ->
            ids.chunked(LocalStore.CHUNK).flatMap { db.outbox().pendingForMany(entity, it) }.filter { it.opId !in except }.map { it.entity to it.recordId }
        }.toSet()

    private suspend fun applyResult(entry: OutboxEntry, result: JsonObject, rescued: MutableList<String>) {
        db.outbox().delete(entry.opId)
        val status = result["status"]!!.jsonPrimitive.content
        val record = result["record"]?.jsonObject
        val copy = result["conflictCopy"]?.jsonObject
        val typedSince = copy?.let { takeUnsentText(entry.recordId) }
        if (record != null) {
            applyServerRecord(record, rebase = true)
        } else if (status == "rejected") {
            val reason = result["reason"]?.jsonPrimitive?.content
            Log.w("Sync", "Odrzucono ${entry.entity} ${entry.recordId}: $reason")
            if (entry.baseVersion == 0L) rescueRejectedCreate(entry, reason, rescued)
        }
        if (copy != null) {
            applyServerRecord(copy, rebase = false)
            typedSince?.let { store.update("block", copy.id(), it) }
        }
    }

    /**
     * Po konflikcie tekst dopisany od czasu wysyłki należy do kopii konfliktowej (to dalszy ciąg tej samej wersji);
     * wysłany do oryginału nadpisałby cudzy tekst. Wyjmuje go z niewysłanych zmian bloku.
     */
    private suspend fun takeUnsentText(blockId: String): JsonObject? {
        var taken: JsonObject? = null
        for (e in db.outbox().allPendingFor("block", blockId)) {
            val patch = AppJson.parseToJsonElement(e.patch).jsonObject
            if (e.inFlight || "text" !in patch) continue
            val (content, rest) = patch.entries.partition { it.key == "text" || it.key == "marks" }
            taken = JsonObject(content.associate { it.toPair() })
            if (rest.isEmpty()) db.outbox().delete(e.opId)
            else db.outbox().upsert(e.copy(patch = JsonObject(rest.associate { it.toPair() }).toString()))
        }
        return taken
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
        // Baza sprzed 0.9.10: mogły się w niej wymieszać dane kilku osób, więc przy pierwszym połączeniu pobieramy
        // wszystko od nowa, a z telefonu zostają tylko niewysłane zmiany
        var unknownOwner = db.meta().get(UserData.OWNER) == null
        var cursor = if (unknownOwner) 0L else db.meta().get(CURSOR)?.toLong() ?: 0L
        val initial = cursor == 0L
        val newMemberships = mutableSetOf<String>()
        val counter = PullCounter()
        while (true) {
            checkSession()
            val page = try {
                api.changes(cursor, null, counter.first)
            } catch (e: ApiException) {
                if (e.status != 410) throw e
                tx { store.trimToUnsent() } // kursor zbyt stary — synchronizacja od zera
                cursor = 0L
                continue
            }
            val cleaned = unknownOwner
            tx {
                if (cleaned) {
                    store.trimToUnsent()
                    myUserId()?.let { db.meta().put(SyncMeta(UserData.OWNER, it)) }
                }
                val content = mutableListOf<JsonObject>()
                for (r in page["records"]!!.jsonArray) {
                    val rec = r.jsonObject
                    if (rec.entity() != "notebookMember" && rec.entity() != "noteMember") {
                        content += rec
                        continue
                    }
                    // Zmiana członkostwa może usunąć lokalnie cały notatnik albo notatkę — kolejność względem reszty ma znaczenie
                    applyPulled(content)
                    content.clear()
                    // Własny, nowo utworzony notatnik (rola owner) mamy w całości lokalnie — nie trzeba go pobierać od zera
                    if (!initial && isMyLiveMembership(rec) && rec["role"]?.jsonPrimitive?.content != "owner" &&
                        db.members().get(rec.id()) == null
                    ) {
                        newMemberships += rec["notebookId"]!!.jsonPrimitive.content
                    }
                    applyServerRecord(rec, rebase = false)
                }
                applyPulled(content)
                for (rv in page["revoked"]?.jsonArray.orEmpty()) {
                    val o = rv.jsonObject
                    removeLocal(o["entity"]!!.jsonPrimitive.content, o["id"]!!.jsonPrimitive.content)
                }
                cursor = page["cursor"]!!.jsonPrimitive.long
                db.meta().put(SyncMeta(CURSOR, cursor.toString()))
            }
            if (cleaned) dropFiles()
            unknownOwner = false
            counter.page(page)
            if (!page["hasMore"]!!.jsonPrimitive.boolean) break
        }
        newMemberships.forEach { backfill(it) }
    }

    /** Licznik pobierania: w pierwszym żądaniu prosi serwer o liczbę pozostałych zmian, dalej dodaje kolejne paczki. */
    private inner class PullCounter {
        var first = true
            private set
        private var done = 0
        private var total: Int? = null

        fun page(page: JsonObject) {
            val hasMore = page["hasMore"]!!.jsonPrimitive.boolean
            done += page["records"]!!.jsonArray.size + (page["revoked"]?.jsonArray?.size ?: 0)
            if (first) total = page["remaining"]?.jsonPrimitive?.int?.let { done + it }
            first = false
            total = total?.let { maxOf(it, done + if (hasMore) 1 else 0) } // doszły zmiany w trakcie pobierania
            if (hasMore) _progress.value = SyncProgress(SyncPhase.PULL, done, total)
        }
    }

    /** Nowe członkostwo: pobieramy dotychczasową zawartość udostępnionego notatnika. */
    private suspend fun backfill(notebookId: String) {
        var cursor = 0L
        val counter = PullCounter()
        while (true) {
            checkSession()
            val page = api.changes(cursor, notebookId, counter.first)
            tx {
                applyPulled(page["records"]!!.jsonArray.map { it.jsonObject })
            }
            counter.page(page)
            cursor = page["cursor"]!!.jsonPrimitive.long
            if (!page["hasMore"]!!.jsonPrimitive.boolean) break
        }
    }

    // ------------------------------------------------------------------ stan lokalny

    /**
     * Rekordy z pull jednym zapisem zbiorczym. Wersje, które już tu są (np. własna zmiana odesłana przez serwer albo
     * linie przeniesionej notatki), pomija; rekordy z niewysłanymi zmianami i członkostwa idą po kolei.
     */
    private suspend fun applyPulled(records: List<JsonObject>) {
        if (records.isEmpty()) return
        val latest = records.associateBy { it.entity() to it.id() } // ten sam rekord dwa razy — liczy się ostatni stan
        val pending = pendingKeys(latest.keys.toList())
        val (single, bulk) = latest.entries.partition { (key, _) -> key in pending || key.first == "notebookMember" }
        single.forEach { (_, rec) -> applyServerRecord(rec, rebase = false) }
        val known = mutableMapOf<Pair<String, String>, Long>()
        for ((entity, keys) in bulk.map { it.key }.groupBy { it.first }) {
            for (ids in keys.map { it.second }.chunked(LocalStore.CHUNK)) {
                when (entity) {
                    "note" -> db.notes().getAll(ids).forEach { known[entity to it.id] = it.version }
                    "block" -> db.blocks().getAll(ids).forEach { known[entity to it.id] = it.version }
                    "attachment" -> db.attachments().getAll(ids).forEach { known[entity to it.id] = it.version }
                }
            }
        }
        store.putMany(bulk.filter { (key, rec) -> (known[key] ?: -1) < rec["version"]!!.jsonPrimitive.long }.map { it.value })
    }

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
        if (entity == "noteMember" && record["userId"]!!.jsonPrimitive.content == myUserId() && record["deleted"]!!.jsonPrimitive.boolean) {
            // Odebrano mi dostęp do notatki — znika stąd, chyba że widzę ją przez notatnik
            store.delete(entity, id)
            val noteId = record["noteId"]!!.jsonPrimitive.content
            val note = db.notes().get(noteId)
            if (note != null && db.notebooks().get(note.notebookId) == null) store.deleteNoteLocally(noteId)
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

    private fun JsonObject.entity() = this["entity"]!!.jsonPrimitive.content

    private fun JsonObject.id() = this["id"]!!.jsonPrimitive.content

    companion object {
        const val CURSOR = "cursor"
    }
}
